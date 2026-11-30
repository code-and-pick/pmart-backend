package com.pmart.ragquery;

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
      "pmart.rag-query.products.enabled=true",
      "pmart.search.create-indices=false",
      "pmart.search.low-stock-threshold=10",
      // 업무 API 주소는 닿지 않는 곳 — 부르면 실패해 결과가 UNKNOWN·빈 경로가 된다
      "pmart.search.product-base-url=http://localhost:1",
      "pmart.search.content-base-url=http://localhost:1",
      "pmart.security.permit-paths[0]=/actuator/health/**",
      "pmart.security.permit-paths[1]=/error",
      "pmart.security.permit-paths[2]=/api/v1/search/products"
    })
@Import(TestJwtConfiguration.class)
@Testcontainers
class ProductSearchIT {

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
            "products-v11",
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
    assertThat(ids(cheap)).containsExactly("P-3", "P-1", "P-2");
    assertThat(
            cheap.path("items").path(0).has("availability")
                && !cheap.path("items").path(0).path("availability").isNull())
        .isFalse();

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
}
