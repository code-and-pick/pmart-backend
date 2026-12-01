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
import org.springframework.http.MediaType;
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
 * 다중 옵션 판매 가능(지시서 1011 C-4) — 실제 ES. 상품의 기대 SKU 집합(skuIds) 전체로 옵션 완전성을 보고, 판매 가능 사본을 쪽 넘김으로 끝까지
 * 읽는다. ProductSearchIT 와 색인을 나눈다(그쪽 관련도 시험이 문서 수에 민감하다). 판매 가능 판정은 현행 정책 그대로(어느 옵션이든 가능 → 가능) — "일부
 * 옵션 판매 가능"과 "모든 옵션 완비"를 나눠 남은 수량을 비운다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "pmart.messaging.domain=rag",
      "pmart.rag-query.products.enabled=true",
      "pmart.search.create-indices=false",
      "pmart.search.low-stock-threshold=10",
      "pmart.search.product-base-url=http://localhost:1",
      "pmart.search.content-base-url=http://localhost:1",
      "pmart.security.permit-paths[0]=/actuator/health/**",
      "pmart.security.permit-paths[1]=/error",
      "pmart.security.permit-paths[2]=/api/v1/search/products",
      "pmart.search.availability-max-delay=PT2M",
      "pmart.search.semantic.enabled=false"
    })
@Import(TestJwtConfiguration.class)
@Testcontainers
class MultiOptionAvailabilityIT extends com.pmart.common.test.PostgresContainerSupport {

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
    r.add("pmart.search.elasticsearch-url", MultiOptionAvailabilityIT::esUrl);
    r.add("pmart.rag-query.elasticsearch-url", MultiOptionAvailabilityIT::esUrl);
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

  static String quoted(List<String> xs) {
    return xs.stream().map(x -> "\"" + x + "\"").toList().toString();
  }

  static void product(String id, String name, List<String> skus) {
    doc(
        "products",
        id,
        """
        {"productId":"%s","name":"%s","categoryIds":["t02"],"primaryCategoryId":"t02",
         "categoryScope":["t02"],"representativeSku":"%s","skuIds":%s,"basePrice":1000,"priceVersion":1,
         "saleState":"ON_SALE","productVersion":1,"contentPublishedAtMs":1,"carriedMfcIds":["MFC-1"]}
        """
            .formatted(id, name, skus.get(0), quoted(skus)));
  }

  static String skuDoc(String mfc, String sku, String productId, int qty) {
    return ("{\"mfcId\":\"%s\",\"sku\":\"%s\",\"productId\":\"%s\",\"availableQty\":%d,"
            + "\"shippableAvailableQty\":%d,\"handlingEnabled\":true,\"version\":1}")
        .formatted(mfc, sku, productId, qty, qty);
  }

  static void sku(String mfc, String sku, String productId, int qty) {
    doc("sku-availability", mfc + ":" + sku, skuDoc(mfc, sku, productId, qty));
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
    // 센터 확인 신호 — 시험 내내 최신
    doc(
        "sku-availability",
        "MFC-1:_checkpoint",
        "{\"mfcId\":\"MFC-1\",\"sku\":\"_checkpoint\",\"version\":1,\"changedAt\":\""
            + java.time.Instant.now().plusSeconds(3600)
            + "\"}");
    doc(
        "search-categories",
        "t02",
        "{\"categoryId\":\"t02\",\"level\":\"TOP\",\"name\":\"가공\",\"path\":\"가공\","
            + "\"treeVersion\":1,\"filterGroups\":[]}");
    // 일부 옵션 누락: 대표 품절, 다른 옵션 5개, 세 번째 옵션 사본 없음
    product("P-7", "옵션양말 세트", List.of("E-00000071", "E-00000072", "E-00000073"));
    sku("MFC-1", "E-00000071", "P-7", 0);
    sku("MFC-1", "E-00000072", "P-7", 5);
    // 비대표 SKU 누락 + 대표 품절 — 예전(대표만 봄)은 SOLD_OUT 으로 단정했다
    product("P-8", "옵션장갑 세트", List.of("E-00000081", "E-00000082"));
    sku("MFC-1", "E-00000081", "P-8", 0);
    // 옵션 다 옴 — 이 센터 수량만(다른 센터에만 있는 수량은 섞이지 않는다)
    product("P-9", "옵션모자 세트", List.of("E-00000091", "E-00000092"));
    sku("MFC-1", "E-00000091", "P-9", 0);
    sku("MFC-1", "E-00000092", "P-9", 4);
    sku("MFC-2", "E-00000092", "P-9", 9);
    // 모든 옵션 품절(다 옴) → SOLD_OUT
    product("P-10", "옵션목도리 세트", List.of("E-00000101", "E-00000102"));
    sku("MFC-1", "E-00000101", "P-10", 0);
    sku("MFC-1", "E-00000102", "P-10", 0);
    // 옵션 2,100개 — 예전 고정 size=2000 한 번 읽기는 뒤 100개를 놓쳤다. 마지막 옵션만 판매 가능
    List<String> many = new ArrayList<>();
    StringBuilder bulk = new StringBuilder();
    for (int i = 0; i < 2100; i++) {
      String s = String.format("E-9%07d", i);
      many.add(s);
      bulk.append("{\"index\":{\"_id\":\"MFC-1:").append(s).append("\"}}\n");
      bulk.append(skuDoc("MFC-1", s, "P-11", i == 2099 ? 2 : 0)).append("\n");
    }
    es().post()
        .uri("/sku-availability/_bulk?refresh=true")
        .contentType(MediaType.parseMediaType("application/x-ndjson"))
        .body(bulk.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .retrieve()
        .toBodilessEntity();
    product("P-11", "옵션대용량 세트", many);
  }

  @LocalServerPort int port;
  @Autowired ObjectMapper mapper;

  JsonNode item(String q, String id) {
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
    for (JsonNode i : mapper.readTree(r.getBody()).path("items")) {
      if (id.equals(i.path("productId").asString())) {
        return i;
      }
    }
    throw new AssertionError(id + " 없음: " + r.getBody());
  }

  @Test
  void partialOptionsAreAvailableButNotCountedAsLowStock() {
    JsonNode socks = item("옵션양말", "P-7");
    assertThat(socks.path("availability").asString()).isEqualTo("AVAILABLE");
    assertThat(socks.path("lowStockQty").isNumber()).as(socks.toString()).isFalse();
  }

  @Test
  void missingNonRepresentativeSkuIsNotSoldOut() {
    assertThat(item("옵션장갑", "P-8").path("availability").asString()).isEqualTo("UNKNOWN");
  }

  @Test
  void completeOptionsUseOnlyThisCenter() {
    JsonNode hats = item("옵션모자", "P-9");
    assertThat(hats.path("availability").asString()).isEqualTo("AVAILABLE");
    assertThat(hats.path("lowStockQty").asInt()).isEqualTo(4);
    assertThat(item("옵션목도리", "P-10").path("availability").asString()).isEqualTo("SOLD_OUT");
  }

  @Test
  void copiesArePagedToTheEnd() {
    JsonNode big = item("옵션대용량", "P-11");
    assertThat(big.path("availability").asString()).as(big.toString()).isEqualTo("AVAILABLE");
    assertThat(big.path("lowStockQty").asInt()).isEqualTo(2);
  }
}
