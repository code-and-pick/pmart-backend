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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 상품 검색 rag-query 이전(ADR-0104 초안, 2026-11-30) — 실제 ES(nori). 색인은 LAN 처럼 미리 만들어 둔다(정의 =
 * search-service 의 elasticsearch/*.json, rag-query 는 만들지 않음). 상품 검색 응답이 search-service 와 같은 칸으로
 * 나오고, 판매 가능은 sku-availability, 카테고리 경로는 search-categories 사본에서 오며(업무 API 주소 없음), 토큰 없이 부를 수 있고, 꺼져
 * 있으면 경로가 없다(다른 시험).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "pmart.messaging.domain=rag", // 시험 도우미(common-test)가 메시징을 끌어온다 — rag-query 운영에는 없음
      "pmart.rag-query.products.enabled=true",
      "pmart.search.create-indices=false",
      "pmart.search.low-stock-threshold=10",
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
class ProductSearchIT extends com.pmart.common.test.PostgresContainerSupport {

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
    r.add("pmart.search.elasticsearch-url", ProductSearchIT::esUrl);
    r.add("pmart.rag-query.elasticsearch-url", ProductSearchIT::esUrl);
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

  @BeforeAll
  static void seed() throws Exception {
    // LAN 의 es-init 처럼: 동의어 집합(상품 분석기가 가리킨다) → 색인·별칭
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
    long now = System.currentTimeMillis();
    doc(
        "products",
        "P-1",
        """
        {"productId":"P-1","name":"국산콩 두부 300g","categoryIds":["t01-c01"],"primaryCategoryId":"t01-c01",
         "categoryScope":["t01","t01-c01"],"representativeSku":"E-00000001","basePrice":1900,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":["MFC-1"]}
        """
            .formatted(now - 2000));
    doc(
        "products",
        "P-2",
        """
        {"productId":"P-2","name":"부침 두부 400g","categoryIds":["t01-c01"],"primaryCategoryId":"t01-c01",
         "categoryScope":["t01","t01-c01"],"representativeSku":"E-00000002","basePrice":2500,"priceVersion":3,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":["MFC-1"]}
        """
            .formatted(now - 1000));
    doc(
        "products",
        "P-3",
        """
        {"productId":"P-3","name":"콜라 제로 500ml","categoryIds":["t02"],"primaryCategoryId":"t02",
         "categoryScope":["t02"],"representativeSku":"E-00000003","basePrice":1500,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":[]}
        """
            .formatted(now));
    // 옵션 완전성: P-4 대표 SKU E-00000004 는 사본에 없고, 다른 옵션 E-00000005 만 품절로 있다
    doc(
        "products",
        "P-4",
        """
        {"productId":"P-4","name":"곤약젤리 150g","categoryIds":["t02"],"primaryCategoryId":"t02",
         "categoryScope":["t02"],"representativeSku":"E-00000004","basePrice":9000,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":["MFC-1"]}
        """
            .formatted(now - 3000));
    doc(
        "sku-availability",
        "MFC-1:E-00000005",
        """
        {"mfcId":"MFC-1","sku":"E-00000005","productId":"P-4","availableQty":0,"shippableAvailableQty":0,
         "handlingEnabled":true,"version":1}
        """);
    // 원재료 순서(products-v12): 둘 다 땅콩 함유, 땅콩이 첫 원재료인 땅콩버터가 막걸리(쌀이 첫 원재료)보다 위
    doc(
        "products",
        "P-5",
        """
        {"productId":"P-5","name":"우도땅콩 막걸리 750ml","categoryIds":["t02"],"primaryCategoryId":"t02",
         "categoryScope":["t02"],"representativeSku":"E-00000006","basePrice":9500,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":[],
         "allergens":{"contains":["땅콩"]},"ingredients":["정제수","쌀(국산)","땅콩(국산)"],
         "ingredientFirst":"정제수","ingredientTop3":["정제수","쌀(국산)","땅콩(국산)"]}
        """
            .formatted(now - 4000));
    doc(
        "products",
        "P-6",
        """
        {"productId":"P-6","name":"크런치 버터 462g","categoryIds":["t02"],"primaryCategoryId":"t02",
         "categoryScope":["t02"],"representativeSku":"E-00000007","basePrice":9600,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":%d,"carriedMfcIds":[],
         "allergens":{"contains":["땅콩"]},"ingredients":["땅콩(미국산) 90%%","설탕","정제소금"],
         "ingredientFirst":"땅콩(미국산) 90%%","ingredientTop3":["땅콩(미국산) 90%%","설탕","정제소금"]}
        """
            .formatted(now - 5000));
    doc(
        "sku-discounts",
        "E-00000002",
        """
        {"sku":"E-00000002","priceVersion":3,"unitDiscount":500,"salePrice":2000,"ratePercent":20,
         "promotionName":"두부 기획전"}
        """);
    doc(
        "sku-availability",
        "MFC-1:E-00000001",
        """
        {"mfcId":"MFC-1","sku":"E-00000001","productId":"P-1","availableQty":3,"shippableAvailableQty":3,
         "handlingEnabled":true,"version":1}
        """);
    doc(
        "sku-availability",
        "MFC-1:E-00000002",
        """
        {"mfcId":"MFC-1","sku":"E-00000002","productId":"P-2","availableQty":0,"shippableAvailableQty":0,
         "handlingEnabled":true,"version":1}
        """);
    // 센터 확인 신호(최신성): MFC-1 방금, MFC-2 10분 전(허용 2분 넘음), MFC-3 없음
    doc(
        "sku-availability",
        "MFC-1:_checkpoint",
        "{\"mfcId\":\"MFC-1\",\"sku\":\"_checkpoint\",\"version\":1,\"changedAt\":\""
            + java.time.Instant.now()
            + "\"}");
    doc(
        "sku-availability",
        "MFC-2:_checkpoint",
        "{\"mfcId\":\"MFC-2\",\"sku\":\"_checkpoint\",\"version\":1,\"changedAt\":\""
            + java.time.Instant.now().minusSeconds(600)
            + "\"}");
    for (String m : List.of("MFC-2", "MFC-3")) {
      doc(
          "sku-availability",
          m + ":E-00000001",
          ("{\"mfcId\":\"%s\",\"sku\":\"E-00000001\",\"productId\":\"P-1\",\"availableQty\":50,"
                  + "\"shippableAvailableQty\":50,\"handlingEnabled\":true,\"version\":1}")
              .formatted(m));
    }
    doc(
        "search-terms",
        "두부",
        "{\"term\":\"두부\",\"jamo\":\""
            + com.pmart.hybridquery.product.domain.Hangul.jamo("두부")
            + "\",\"df\":2}");
    doc(
        "search-categories",
        "t01",
        "{\"categoryId\":\"t01\",\"level\":\"TOP\",\"name\":\"신선\",\"path\":\"신선\",\"treeVersion\":1,\"filterGroups\":[]}");
    doc(
        "search-categories",
        "t01-c01",
        "{\"categoryId\":\"t01-c01\",\"parentId\":\"t01\",\"level\":\"MIDDLE\",\"name\":\"두부\","
            + "\"path\":\"신선 > 두부\",\"treeVersion\":1,\"filterGroups\":[]}");
  }

  @LocalServerPort int port;
  @Autowired ObjectMapper mapper;

  JsonNode search(String query) {
    var r =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(HttpStatusCode::isError, (q, x) -> {})
            .build()
            .get()
            .uri("/search/products" + query)
            .retrieve()
            .toEntity(String.class);
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    lastExit = r.getHeaders().getFirst("X-Pmart-Search-Exit");
    return mapper.readTree(r.getBody());
  }

  static List<String> ids(JsonNode r) {
    List<String> out = new ArrayList<>();
    r.path("items").forEach(i -> out.add(i.path("productId").asString()));
    return out;
  }

  static JsonNode item(JsonNode r, String id) {
    for (JsonNode i : r.path("items")) {
      if (id.equals(i.path("productId").asString())) {
        return i;
      }
    }
    throw new AssertionError(id + " 없음: " + r);
  }

  @Test
  void searchesProductsFromEsCopiesWithoutToken() {
    JsonNode r = search("?q=두부&mfcId=MFC-1");
    assertThat(ids(r)).containsExactlyInAnyOrder("P-1", "P-2");
    assertThat(r.path("total").asInt()).isEqualTo(2);
    assertThat(r.path("query").asString()).isEqualTo("두부");
    assertThat(r.path("appliedSort").asString()).isEqualTo("RELEVANCE");
    JsonNode tofu = item(r, "P-1");
    assertThat(tofu.path("categoryPath").toString()).isEqualTo("[\"신선\",\"두부\"]"); // 카테고리 사본
    assertThat(tofu.path("availability").asString()).isEqualTo("AVAILABLE"); // 판매 가능 사본
    assertThat(tofu.path("lowStockQty").asInt()).isEqualTo(3); // 임계값 10 이하
    assertThat(tofu.path("carried").asBoolean()).isTrue();
    assertThat(tofu.path("basePrice").asInt()).isEqualTo(1900);
    JsonNode fried = item(r, "P-2");
    assertThat(fried.path("availability").asString()).isEqualTo("SOLD_OUT");
    assertThat(fried.path("salePrice").asInt()).isEqualTo(2000); // 할인 사본(같은 가격 버전)
    assertThat(fried.path("discountRatePercent").asInt()).isEqualTo(20);

    // 센터 없이 가격 낮은 순, 판매 가능 칸은 비움
    JsonNode cheap = search("?sort=PRICE_ASC");
    assertThat(ids(cheap)).containsExactly("P-3", "P-1", "P-2", "P-4", "P-5", "P-6");
    assertThat(
            cheap.path("items").path(0).has("availability")
                && !cheap.path("items").path(0).path("availability").isNull())
        .isFalse();

    // 옵션 완전성: 대표 옵션이 사본에 없으면 남은 옵션이 품절이어도 "품절"이라 하지 않는다
    assertThat(item(search("?q=곤약젤리&mfcId=MFC-1"), "P-4").path("availability").asString())
        .isEqualTo("UNKNOWN");

    // 알레르기 질의: 땅콩이 첫 원재료인 상품이 위(원재료 순서 — 이름에 땅콩이 없어도)
    JsonNode peanut = search("?q=땅콩 함유&includeNotCarried=true");
    assertThat(ids(peanut)).containsSubsequence("P-6", "P-5");

    // 할인 상품만
    assertThat(ids(search("?onSale=true"))).containsExactly("P-2");

    // 커서(쪽 크기 1)
    JsonNode p1 = search("?sort=PRICE_ASC&size=1");
    assertThat(ids(p1)).containsExactly("P-3");
    String next = p1.path("page").path("nextCursor").asString();
    assertThat(ids(search("?sort=PRICE_ASC&size=1&cursor=" + next))).containsExactly("P-1");

    // 0건이면 비슷한 상품(이름이 비슷한 것 없으면 인기 상품)
    JsonNode none = search("?q=하마&mfcId=MFC-1&includeNotCarried=true");
    assertThat(none.path("total").asInt()).isZero();
    assertThat(none.path("similarItems").isArray()).isTrue();
    assertThat(none.path("similarItems").size()).isGreaterThan(0);
  }

  /**
   * 판정(지시서 §6 · §10.1·10.3): 상품명이 맞으면 ES 에서 끝 — 검색어 임베딩 0회(캐시도 아님 — 처음 보는 검색어). 낱말 일부만 맞거나 0건이면 그때만
   * 임베딩. 다음 쪽은 첫 쪽 방식을 커서로 이어 쓴다. 검색어 없음은 판정 대상 아님.
   */
  @Test
  void enoughKeywordResultsSkipEmbeddingAndOthersUseIt() {
    stubEmbed();
    ollama.resetRequests();
    search("?q=부침 두부&mfcId=MFC-1");
    assertThat(lastExit).startsWith("ES:NAME_MATCH:");
    assertThat(embedCalls()).as("충분 — 임베딩 0회").isZero();

    search("?q=두부&mfcId=MFC-1&sort=PRICE_ASC"); // 표시 정렬이 달라도 판정은 관련도 순으로
    assertThat(lastExit).startsWith("ES:NAME_MATCH:");
    assertThat(embedCalls()).isZero();

    search("?sort=NEWEST");
    assertThat(lastExit).isEqualTo("KEYWORD");
    assertThat(embedCalls()).isZero();

    JsonNode partial = search("?q=매운 두부&mfcId=MFC-1&includeNotCarried=true");
    assertThat(lastExit).startsWith("VECTOR:");
    assertThat(embedCalls()).as("부족 — 그때만 임베딩").isEqualTo(1);
    assertThat(partial.path("total").isNumber()).isTrue();

    // 최신성(지시서 §7.4): 신호가 허용 지연 안이면 CURRENT·asOf = 확인 시각, 넘으면 STALE·모두 UNKNOWN, 없으면 UNAVAILABLE
    JsonNode fresh = search("?q=국산콩&mfcId=MFC-1");
    assertThat(fresh.path("asOf").path("freshness").asString()).isEqualTo("CURRENT");
    assertThat(item(fresh, "P-1").path("availability").asString()).isEqualTo("AVAILABLE");
    JsonNode stale = search("?q=국산콩&mfcId=MFC-2&includeNotCarried=true");
    assertThat(stale.path("asOf").path("freshness").asString()).isEqualTo("STALE");
    assertThat(item(stale, "P-1").path("availability").asString())
        .as("사본은 50개지만 오래됨 — 모름")
        .isEqualTo("UNKNOWN");
    assertThat(stale.path("asOf").path("asOf").asString()).isNotBlank();
    JsonNode none3 = search("?q=국산콩&mfcId=MFC-3&includeNotCarried=true");
    assertThat(none3.path("asOf").path("freshness").asString()).isEqualTo("UNAVAILABLE");
    assertThat(item(none3, "P-1").path("availability").asString()).isEqualTo("UNKNOWN");
    JsonNode noCenter = search("?q=국산콩");
    assertThat(noCenter.path("asOf").path("freshness").asString()).isEqualTo("CURRENT");

    // 오타: 키워드 0건이어도 벡터보다 교정이 먼저 — "두뷰" → "두부" 로 ES 에서 끝(임베딩 0회)
    ollama.resetRequests();
    JsonNode typo = search("?q=두뷰&mfcId=MFC-1");
    assertThat(typo.path("correctedQuery").asString()).isEqualTo("두부");
    assertThat(ids(typo)).containsExactlyInAnyOrder("P-1", "P-2");
    assertThat(lastExit).startsWith("ES:NAME_MATCH:");
    assertThat(embedCalls()).as("교정으로 끝 — 임베딩 0회").isZero();

    // 첫 쪽이 ES 면 다음 쪽도 ES(다시 판정하지 않음)
    ollama.resetRequests();
    JsonNode p1 = search("?q=두부&mfcId=MFC-1&size=1");
    assertThat(lastExit).startsWith("ES:NAME_MATCH:");
    search("?q=두부&mfcId=MFC-1&size=1&cursor=" + p1.path("page").path("nextCursor").asString());
    assertThat(lastExit).isEqualTo("ES_CURSOR");
    assertThat(embedCalls()).isZero();
  }

  org.springframework.http.ResponseEntity<String> call(
      org.springframework.http.HttpMethod method, String path, String token) {
    var spec =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(HttpStatusCode::isError, (q, x) -> {})
            .build()
            .method(method)
            .uri(path)
            .header("X-Source-System", "it")
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString());
    if (token != null) {
      spec = spec.header("Authorization", "Bearer " + token);
    }
    return spec.retrieve().toEntity(String.class);
  }

  /**
   * 검색 조회 전부 rag-query 로(ADR-0106) — 자동완성·필터·카테고리 이미지는 토큰 없이, 0건 검색어는 MD·운영 관리자만, 최근 검색어는 고객 본인
   * (조회·삭제). search-service 와 같은 응답 모양.
   */
  @Test
  void movedSearchQueriesAnswerFromEs() {
    var get = org.springframework.http.HttpMethod.GET;
    // 자동완성: q 있으면 keywords, 없으면 keywords 빈 목록 + popular
    var sug =
        call(
            get,
            "/search/suggestions?q="
                + java.net.URLEncoder.encode("두", java.nio.charset.StandardCharsets.UTF_8),
            null);
    assertThat(sug.getStatusCode().value()).as(sug.getBody()).isEqualTo(200);
    JsonNode sj = mapper.readTree(sug.getBody());
    assertThat(sj.path("keywords").isArray()).isTrue();
    assertThat(sj.path("popular").isArray()).isTrue();
    JsonNode first = mapper.readTree(call(get, "/search/suggestions", null).getBody());
    assertThat(first.path("keywords").size()).isZero();

    // 필터: 색인 집계 — 응답 모양(attributes·asOf)
    var f =
        call(
            get,
            "/search/filters?q="
                + java.net.URLEncoder.encode("두부", java.nio.charset.StandardCharsets.UTF_8),
            null);
    assertThat(f.getStatusCode().value()).as(f.getBody()).isEqualTo(200);
    JsonNode fj = mapper.readTree(f.getBody());
    assertThat(fj.path("attributes").isArray()).isTrue();
    assertThat(fj.path("asOf").path("freshness").asString()).isEqualTo("CURRENT");

    // 카테고리 이미지: 카테고리마다 1위 상품 사진(사진 있는 상품만)
    var ci = call(get, "/search/category-images", null);
    assertThat(ci.getStatusCode().value()).as(ci.getBody()).isEqualTo(200);
    JsonNode cj = mapper.readTree(ci.getBody());
    assertThat(cj.path("items").isArray()).isTrue();
    for (JsonNode it : cj.path("items")) {
      assertThat(it.path("imageUrl").asString()).isNotBlank();
      assertThat(it.path("categoryId").asString()).isNotBlank();
    }

    // 0건 검색어: MD 200, 고객 403
    var zr =
        call(
            get,
            "/search/zero-result-keywords?days=7",
            com.pmart.common.test.TestJwt.operator("md-1", List.of("MD"), List.of()));
    assertThat(zr.getStatusCode().value()).as(zr.getBody()).isEqualTo(200);
    assertThat(mapper.readTree(zr.getBody()).path("items").isArray()).isTrue();
    assertThat(
            call(
                    get,
                    "/search/zero-result-keywords?days=7",
                    com.pmart.common.test.TestJwt.customer("CUS-Z"))
                .getStatusCode()
                .value())
        .isEqualTo(403);

    // 최근 검색어: 고객 본인 — 조회·한 개 삭제·전체 삭제(멱등 204), 직원 403
    String cus = com.pmart.common.test.TestJwt.customer("CUS-R");
    var rl = call(get, "/me/recent-searches", cus);
    assertThat(rl.getStatusCode().value()).as(rl.getBody()).isIn(200, 422);
    if (rl.getStatusCode().value() == 200) {
      assertThat(mapper.readTree(rl.getBody()).path("items").isArray()).isTrue();
      assertThat(
              call(
                      org.springframework.http.HttpMethod.DELETE,
                      "/me/recent-searches/"
                          + java.net.URLEncoder.encode(
                              "두부", java.nio.charset.StandardCharsets.UTF_8),
                      cus)
                  .getStatusCode()
                  .value())
          .isEqualTo(204);
      assertThat(
              call(org.springframework.http.HttpMethod.DELETE, "/me/recent-searches", cus)
                  .getStatusCode()
                  .value())
          .isEqualTo(204);
    }
    assertThat(
            call(
                    get,
                    "/me/recent-searches",
                    com.pmart.common.test.TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()))
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }

  /**
   * 검색어 안의 가격 조건(지시서 1011 §6.2): "두부 2천원 이하"는 검색어 "두부" + 기본가 ≤ 2000. 파라미터가 있으면 파라미터가 이긴다. 가격만 있으면
   * 검색어 없이 가격 범위.
   */
  @Test
  void priceConditionInQueryBecomesPriceRange() {
    JsonNode r = search("?q=두부 2천원 이하&mfcId=MFC-1");
    assertThat(ids(r)).containsExactly("P-1"); // 1900원 — 2500원 부침 두부는 빠진다
    assertThat(r.path("appliedPriceRange").path("source").asString()).isEqualTo("QUERY");
    assertThat(r.path("appliedPriceRange").path("max").asLong()).isEqualTo(2000L);
    assertThat(r.path("appliedPriceRange").path("min").isNull()).isTrue();
    assertThat(r.path("appliedPriceRange").path("text").asString()).isEqualTo("2천원 이하");

    JsonNode param = search("?q=두부&maxPrice=3000&mfcId=MFC-1");
    assertThat(param.path("appliedPriceRange").path("source").asString()).isEqualTo("PARAM");
    assertThat(ids(param)).containsExactlyInAnyOrder("P-1", "P-2");

    JsonNode only = search("?q=2천원 이하&includeNotCarried=true&sort=PRICE_ASC");
    assertThat(ids(only)).containsExactly("P-3", "P-1"); // 1500·1900

    // 다음 쪽도 같은 검색어 → 같은 가격 조건(2026-12-01 고침 — 전에는 첫 쪽만)
    JsonNode first = search("?q=두부 3천원 이하&mfcId=MFC-1&size=1");
    String next = first.path("page").path("nextCursor").asString();
    JsonNode second = search("?q=두부 3천원 이하&mfcId=MFC-1&size=1&cursor=" + next);
    assertThat(second.path("appliedPriceRange").path("max").asLong()).isEqualTo(3000L);
    assertThat(ids(first).size() + ids(second).size()).isEqualTo(2); // P-1·P-2
    assertThat(ids(second)).doesNotContainAnyElementsOf(ids(first));

    // 가격 조건이 없으면 null, 취향("저렴한")은 조건이 아니다
    assertThat(search("?q=두부&mfcId=MFC-1").path("appliedPriceRange").isNull()).isTrue();
    assertThat(search("?q=저렴한 두부&mfcId=MFC-1").path("appliedPriceRange").isNull()).isTrue();
  }
}
