package com.pmart.hybridquery;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.TestJwtConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

/**
 * 상품 검색 판정 보완(지시서 1011 §8.1) — 실제 ES. 검색어에 카테고리 낱말("라면")이 있으면 벡터 후보는 그 카테고리 안에서만(뜻이 같은 떡볶이가 "매운 라면"
 * 결과로 들어오지 않게), 취향 낱말("저렴한")은 필수 키워드에서 뗀다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "pmart.messaging.domain=rag", // 시험 도우미(common-test)가 메시징을 끌어온다 — rag-query 운영에는 없음
      "pmart.rag-query.products.enabled=true",
      "pmart.search.create-indices=false",
      "pmart.search.low-stock-threshold=10",
      "pmart.search.nutrition.low-sugar-g=5",
      "pmart.search.nutrition.low-sugar-ml=2.5",
      "pmart.search.nutrition.low-sodium-mg=120",
      "pmart.search.nutrition.high-protein-g=11",
      "pmart.search.nutrition.high-protein-ml=5.5",
      // 업무 API 주소는 닿지 않는 곳 — 부르면 실패해 결과가 UNKNOWN·빈 경로가 된다
      "pmart.search.product-base-url=http://localhost:1",
      "pmart.search.content-base-url=http://localhost:1",
      "pmart.security.permit-paths[0]=/actuator/health/**",
      "pmart.security.permit-paths[1]=/error",
      "pmart.security.permit-paths[2]=/api/v1/search/products",
      "pmart.security.permit-paths[3]=/api/v1/search/suggestions",
      "pmart.security.permit-paths[4]=/api/v1/search/filters",
      "pmart.security.permit-paths[5]=/api/v1/search/category-images",
      // 판정(ADR-0104 지시서 §6) — 의미 검색은 켜고 ollama 는 WireMock 으로 호출 수를 센다
      "pmart.search.judge.top-k=5",
      "pmart.search.availability-max-delay=PT2M",
      "pmart.search.correction.few-results=3",
      "pmart.search.judge.min-ratio=0.6",
      "pmart.search.semantic.enabled=true",
      "pmart.search.semantic.ollama-base-url=${ollama.url}",
      "pmart.search.semantic.embedding-model=test-embed",
      "pmart.search.semantic.similarity=0.5",
      "pmart.search.semantic.knn-boost=3",
      "pmart.search.semantic.knn-k=20",
      "pmart.search.semantic.query-timeout=PT1.5S"
    })
@org.wiremock.spring.EnableWireMock(
    @org.wiremock.spring.ConfigureWireMock(name = "ollama", baseUrlProperties = "ollama.url"))
@Import(TestJwtConfiguration.class)
@Testcontainers
class SemanticCategoryScopeIT extends com.pmart.common.test.PostgresContainerSupport {

  @org.wiremock.spring.InjectWireMock("ollama")
  com.github.tomakehurst.wiremock.WireMockServer ollama;

  String lastExit;

  int embedCalls() {
    return ollama
        .findAll(
            com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
                com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo("/api/embed")))
        .size();
  }

  void stubEmbed() {
    StringBuilder v = new StringBuilder();
    for (int i = 0; i < 1024; i++) {
      v.append(i == 0 ? "" : ",").append(i == 0 ? "1.0" : "0.0");
    }
    ollama.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.post(
                com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo("/api/embed"))
            .willReturn(
                com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"embeddings\":[[" + v + "]]}")));
  }

  @Container
  static final GenericContainer<?> ES =
      new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.18.0")
          .withEnv("discovery.type", "single-node")
          .withEnv("xpack.security.enabled", "false")
          .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
          .withCommand(
              "sh",
              "-c",
              "bin/elasticsearch-plugin list | grep -q analysis-nori"
                  + " || bin/elasticsearch-plugin install --batch analysis-nori;"
                  + " exec /usr/local/bin/docker-entrypoint.sh eswrapper")
          .withExposedPorts(9200)
          .waitingFor(Wait.forHttp("/").forPort(9200).withStartupTimeout(Duration.ofMinutes(5)));

  static final Path DEFS = Path.of("../search-service/src/main/resources/elasticsearch");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("pmart.search.elasticsearch-url", SemanticCategoryScopeIT::esUrl);
    r.add("pmart.rag-query.elasticsearch-url", SemanticCategoryScopeIT::esUrl);
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  static RestClient es() {
    return RestClient.builder()
        .baseUrl(esUrl())
        .defaultHeader("Content-Type", "application/json")
        .build();
  }

  static void index(String def) throws Exception {
    String alias = def.replaceAll("-v\\d+$", "");
    es().put()
        .uri("/" + def)
        .body(Files.readString(DEFS.resolve(def + ".json")))
        .retrieve()
        .toBodilessEntity();
    es().post()
        .uri("/_aliases")
        .body("{\"actions\":[{\"add\":{\"index\":\"" + def + "\",\"alias\":\"" + alias + "\"}}]}")
        .retrieve()
        .toBodilessEntity();
  }

  static void doc(String alias, String id, String json) {
    es().put()
        .uri("/" + alias + "/_doc/{id}?refresh=true", id)
        .body(json)
        .retrieve()
        .toBodilessEntity();
  }

  static String vec() {
    StringBuilder v = new StringBuilder("[");
    for (int i = 0; i < 1024; i++) {
      v.append(i == 0 ? "1.0" : ",0.0");
    }
    return v.append("]").toString();
  }

  static void product(String id, String name, String cat, List<String> scope) {
    doc(
        "products",
        id,
        """
        {"productId":"%s","name":"%s","categoryIds":["%s"],"primaryCategoryId":"%s","categoryScope":%s,
         "representativeSku":"E-%s","basePrice":3000,"priceVersion":1,"saleState":"ON_SALE","productVersion":1,
         "contentPublishedAtMs":1,"carriedMfcIds":["MFC-1"],"semanticVector":%s,"semanticHash":"h"}
        """
            .formatted(
                id,
                name,
                cat,
                cat,
                scope.stream().map(x -> "\"" + x + "\"").toList().toString(),
                id,
                vec()));
  }

  static void category(String id, String parent, String level, String name, String path) {
    doc(
        "search-categories",
        id,
        ("{\"categoryId\":\"%s\",%s\"level\":\"%s\",\"name\":\"%s\",\"path\":\"%s\","
                + "\"treeVersion\":1,\"filterGroups\":[]}")
            .formatted(
                id, parent == null ? "" : "\"parentId\":\"" + parent + "\",", level, name, path));
  }

  @BeforeAll
  static void seed() throws Exception {
    es().put()
        .uri("/_synonyms/pmart-product-synonyms")
        .body("{\"synonyms_set\":[]}")
        .retrieve()
        .toBodilessEntity();
    for (String def :
        List.of(
            "products-v12",
            "sku-discounts-v1",
            "sku-availability-v1",
            "search-categories-v1",
            "search-terms-v1",
            "search-log-v1",
            "search-recent-v1",
            "sku-prices-v1",
            "sku-handlings-v1",
            "search-synonym-rules-v1")) {
      index(def);
    }
    category("p02", null, "TOP", "라면·면", "라면·면");
    category("p02-c01", "p02", "SUB", "봉지라면", "라면·면 > 봉지라면");
    category("p05", null, "TOP", "분식·야식", "분식·야식");
    category("p05-c01", "p05", "SUB", "떡볶이", "분식·야식 > 떡볶이");
    product("R-1", "얼큰 국물 라면 5입", "p02-c01", List.of("p02", "p02-c01"));
    product("T-1", "매콤 국물 떡볶이", "p05-c01", List.of("p05", "p05-c01"));
    // 카테고리 낱말 키워드 거르기(§8.1 사용자 결정 (나)) — 설명에만 "라면"이 있는 다른 분류 상품, 다른 분류의 냄비
    category("p99", null, "TOP", "주방용품", "주방용품");
    doc(
        "products",
        "D-1",
        """
        {"productId":"D-1","name":"햄 듬뿍 부대찌개","description":"라면사리 넣어 끓이면 좋아요","categoryIds":["p05-c01"],
         "primaryCategoryId":"p05-c01","categoryScope":["p05","p05-c01"],"basePrice":8000,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":1,"carriedMfcIds":["MFC-1"]}
        """);
    doc(
        "products",
        "K-1",
        """
        {"productId":"K-1","name":"라면 냄비 18cm","categoryIds":["p99"],"primaryCategoryId":"p99","categoryScope":["p99"],
         "basePrice":9000,"priceVersion":1,"saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":1,
         "carriedMfcIds":["MFC-1"]}
        """);
    // 영양 낱말(§6.2) — 100g 당 당류 3g(저당)·30g
    for (String[] c : new String[][] {{"S-1", "무설탕 쿠키", "3"}, {"S-2", "달달 쿠키", "30"}}) {
      doc(
          "products",
          c[0],
          """
          {"productId":"%s","name":"%s","categoryIds":["p99"],"primaryCategoryId":"p99","categoryScope":["p99"],
           "basePrice":2000,"priceVersion":1,"saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":1,
           "carriedMfcIds":["MFC-1"],"nutrition":{"basisUnit":"G","sugarsG":%s}}
          """
              .formatted(c[0], c[1], c[2]));
    }
    // 상품 비교(§8.2) — 영양 기준이 같은 두 상품, 원산지는 하나만 있음
    for (String[] c :
        new String[][] {
          {"C-1", "가나초코바 40g", "1500", "210", "\"originText\":\"국산\","},
          {"C-2", "누가초코바 40g", "1300", "195", ""}
        }) {
      doc(
          "products",
          c[0],
          """
          {"productId":"%s","name":"%s","categoryIds":["p05-c01"],"primaryCategoryId":"p05-c01","categoryScope":["p05","p05-c01"],
           "basePrice":%s,"priceVersion":1,"saleState":"ON_SALE","productVersion":1,"updatedAtMs":1764000000000,%s
           "nutrition":{"basisUnit":"1개(40g)","energyKcal":%s,"sugarsG":20.5},"allergens":{"contains":["우유","대두"]}}
          """
              .formatted(c[0], c[1], c[2], c[4], c[3]));
    }
  }

  @LocalServerPort int port;
  @Autowired ObjectMapper mapper;

  List<String> ids(String q) {
    var r =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(HttpStatusCode::isError, (x, y) -> {})
            .build()
            .get()
            .uri("/search/products?q=" + q + "&mfcId=MFC-1")
            .retrieve()
            .toEntity(String.class);
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    lastExit = r.getHeaders().getFirst("X-Pmart-Search-Exit");
    List<String> out = new ArrayList<>();
    mapper
        .readTree(r.getBody())
        .path("items")
        .forEach(i -> out.add(i.path("productId").asString()));
    return out;
  }

  @Test
  void categoryWordKeepsSemanticCandidatesInsideThatCategory() {
    stubEmbed();
    // 키워드는 R-1 만 맞고(라면) 판정 부족 → 벡터 보완. 떡볶이는 벡터가 같아도 라면 카테고리 밖이라 빠진다
    assertThat(ids("매운 라면")).as(lastExit).containsExactly("R-1");
    // 카테고리 낱말이 없으면 거르지 않는다(벡터가 같은 둘 다)
    assertThat(ids("얼큰한 국물 요리")).as(lastExit).contains("T-1");
  }

  @Test
  void preferenceWordsAreNotRequiredKeywords() {
    stubEmbed();
    assertThat(ids("저렴한 라면")).as(lastExit).contains("R-1");
    assertThat(lastExit).startsWith("ES:");
  }

  @Autowired com.pmart.hybridquery.application.ProductCompare compare;

  /** 상품 비교표(지시서 1011 §8.2, 사용자 "코드 비교표만") — 확인된 칸만, 차이는 코드가, 모르는 칸은 null, 대상이 불확실하면 다시 묻는다. */
  @Test
  void productComparisonTableFromCopy() {
    var c = compare.compare("가나초코바랑 누가초코바 차이가 뭐예요?");
    assertThat(c.status()).isEqualTo(com.pmart.hybridquery.application.ProductCompare.Status.READY);
    assertThat(c.products()).extracting(p -> p.productId()).containsExactly("C-1", "C-2");
    var rows =
        new java.util.HashMap<String, com.pmart.hybridquery.application.ProductCompare.Row>();
    c.rows().forEach(r -> rows.put(r.field(), r));
    assertThat(rows.get("basePrice").values()).containsExactly(1500L, 1300L);
    assertThat(rows.get("basePrice").difference()).isEqualTo(200L);
    assertThat(rows.get("nutrition.energyKcal").values()).containsExactly(210L, 195L);
    assertThat(rows.get("nutrition.energyKcal").difference())
        .as("기준량을 몰라 영양 차이는 계산하지 않는다")
        .isNull();
    assertThat(rows.get("nutrition.sodiumMg").values()).containsExactly(null, null); // 모름 — 지어내지 않음
    assertThat(rows.get("originText").values()).containsExactly("국산", null);
    assertThat(rows.get("allergens").values()).containsExactly("우유, 대두", "우유, 대두");
    assertThat(rows.get("category").values().get(0)).isEqualTo("분식·야식 > 떡볶이");

    // 없는 상품·하나뿐 → 다시 묻는다(대상을 지어내지 않음)
    var unknown = compare.compare("가나초코바랑 하마과자 차이");
    assertThat(unknown.status())
        .isEqualTo(com.pmart.hybridquery.application.ProductCompare.Status.NEED_TARGETS);
    assertThat(unknown.candidates()).containsKey("하마과자");
    // 낱말에 든 상품이 여럿이면 고르지 않는다("초코바" → 가나·누가)
    var vague = compare.compare("초코바랑 누가초코바 차이");
    assertThat(vague.status())
        .isEqualTo(com.pmart.hybridquery.application.ProductCompare.Status.NEED_TARGETS);
    // 붙여 쓴 이름("가나초코바")은 nori 가 한 낱말로 보아 "초코바" 후보가 비어 나올 수 있다 — 그래도 고르지 않고 다시 묻는다
    assertThat(vague.candidates()).containsKey("초코바");
    assertThat(compare.compare("가나초코바 차이").status())
        .isEqualTo(com.pmart.hybridquery.application.ProductCompare.Status.NEED_TARGETS);
  }

  /** 사용자 결정 (나): 카테고리 낱말 검색은 키워드 결과도 그 카테고리 안에서만, 거른 결과가 0건이면 거르지 않음. */
  @Test
  void categoryWordAlsoFiltersKeywordResultsWithFallback() {
    stubEmbed();
    List<String> ramen = ids("라면");
    assertThat(ramen).as(lastExit).contains("R-1").doesNotContain("D-1", "K-1");
    // "라면 냄비" — 라면 카테고리 안에는 없으니 거르지 않은 검색 그대로(냄비가 나온다)
    assertThat(ids("라면 냄비")).as(lastExit).contains("K-1");
  }

  /** 영양 강조 낱말("저당 쿠키")은 기존 영양 필터로 — 원천 영양 값으로만(지시서 1011 §6.2). */
  @Test
  void nutritionWordBecomesNutritionFilter() {
    stubEmbed();
    assertThat(ids("저당 쿠키")).as(lastExit).containsExactly("S-1");
    assertThat(ids("쿠키")).as(lastExit).contains("S-1", "S-2");
  }
}
