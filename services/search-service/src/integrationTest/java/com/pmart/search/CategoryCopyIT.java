package com.pmart.search;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.pmart.common.test.EventEnvelopeFixtures;
import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 카테고리 트리·필터 패널 사본(상품 검색 ES First 단계 2) — 실제 ES + PostgreSQL + Kafka, product-service 는 WireMock.
 * 다시 채우기 API 가 지금 판(1)을 쓰고, CategoryChanged(TREE, 판 2)가 새 판을 쓰며 판 2 에 없는 노드를 지우고, 옛 판 사건·NODE 사건·다른
 * 상품 사건은 아무것도 하지 않는다. 패널은 노드에 붙은 것 그대로, 조상 id 는 최상위부터, 노출 여부는 담지 않는다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.search.projection.enabled=true",
      "spring.cloud.function.definition=categoryEvents",
      "spring.cloud.stream.bindings.categoryEvents-in-0.destination=commerce.product.v1",
      "spring.cloud.stream.bindings.categoryEvents-in-0.group=search-category-it"
    })
@EnableWireMock(
    @ConfigureWireMock(
        name = "product",
        baseUrlProperties = {"pmart.search.product-base-url"}))
@Import(TestJwtConfiguration.class)
class CategoryCopyIT extends PostgresKafkaContainerSupport {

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

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("pmart.search.elasticsearch-url", CategoryCopyIT::esUrl);
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  @InjectWireMock("product")
  WireMockServer product;

  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired ObjectMapper mapper;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  RestClient es() {
    return RestClient.builder()
        .baseUrl(esUrl())
        .defaultHeader("Content-Type", "application/json")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  JsonNode doc(String id) {
    return mapper.readTree(
        es().get().uri("/search-categories/_doc/{id}", id).retrieve().body(String.class));
  }

  static String node(String id, String parent, String level, String name, String path) {
    return "{\"categoryId\":\"%s\",\"parentId\":%s,\"level\":\"%s\",\"name\":\"%s\",\"path\":\"%s\",\"sortOrder\":1,\"exposed\":true}"
        .formatted(id, parent == null ? "null" : "\"" + parent + "\"", level, name, path);
  }

  void stubTree(Integer version, int body, String... nodes) {
    MappingBuilder m = get(urlPathEqualTo("/api/v1/categories/tree"));
    m =
        version == null
            ? m.withQueryParam("version", absent())
            : m.withQueryParam("version", equalTo(version.toString()));
    product.stubFor(
        m.willReturn(
            aResponse()
                .withHeader("Content-Type", "application/json; charset=utf-8")
                .withBody(
                    "{\"version\":"
                        + body
                        + ",\"effectiveFrom\":\"2026-11-30T00:00:00Z\",\"nodes\":["
                        + String.join(",", nodes)
                        + "]}")));
  }

  void stubFilters() {
    product.stubFor(
        get(urlPathMatching("/api/v1/categories/.+/filters"))
            .atPriority(5)
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"code\":\"NOT_FOUND\"}")));
    product.stubFor(
        get(urlPathEqualTo("/api/v1/categories/p01-c01/filters"))
            .atPriority(1)
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"categoryId\":\"p01-c01\",\"groups\":[{\"filterGroupId\":\"g-spicy\","
                            + "\"name\":\"맵기\",\"selectionMode\":\"MULTIPLE\",\"common\":false,"
                            + "\"options\":[\"순한맛\",\"매운맛\"]}]}")));
  }

  void send(String type, long version, Map<String, Object> payload) {
    String ev =
        EventEnvelopeFixtures.envelope(type)
            .from("product-service")
            .aggregate("Category", "category-tree", version)
            .payload(payload)
            .buildJson();
    kafka.send("commerce.product.v1", "category-tree", ev).join();
  }

  static void await(BooleanSupplier ok, String what) throws InterruptedException {
    Instant until = Instant.now().plusSeconds(60);
    while (Instant.now().isBefore(until)) {
      if (ok.getAsBoolean()) {
        return;
      }
      Thread.sleep(300);
    }
    throw new AssertionError("기다림 초과: " + what);
  }

  static boolean awaitQuietly(BooleanSupplier ok, int seconds) throws InterruptedException {
    Instant until = Instant.now().plusSeconds(seconds);
    while (Instant.now().isBefore(until)) {
      if (ok.getAsBoolean()) {
        return true;
      }
      Thread.sleep(300);
    }
    return false;
  }

  static Map<String, Object> tree(int v) {
    return Map.of(
        "categoryId", "category-tree",
        "state", "EFFECTIVE",
        "version", v,
        "scope", "TREE",
        "treeVersion", v);
  }

  @Test
  void treeVersionsReplaceNodesAndOldEventsDoNothing() throws Exception {
    stubFilters();
    String top = node("p01", null, "TOP", "면·라면", "면·라면");
    String mid = node("p01-c01", "p01", "MIDDLE", "라면", "면·라면 > 라면");
    String chip = node("p01-c01-l01", "p01-c01", "CHIP1", "봉지라면", "면·라면 > 라면 > 봉지라면");
    String gone = node("p02", null, "TOP", "없어질 분류", "없어질 분류");
    stubTree(null, 1, top, mid, chip, gone);
    stubTree(1, 1, top, mid, chip, gone);
    stubTree(2, 2, top, mid, chip);

    var r =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultHeader("X-Source-System", "category-it")
            .defaultStatusHandler(HttpStatusCode::isError, (q, x) -> {})
            .build()
            .post()
            .uri("/internal/search-backfills/categories")
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
            .retrieve()
            .toEntity(String.class);
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    JsonNode loaded = mapper.readTree(r.getBody());
    assertThat(loaded.path("treeVersion").asInt()).isEqualTo(1);
    assertThat(loaded.path("nodes").asInt()).isEqualTo(4);
    assertThat(loaded.path("panels").asInt()).isEqualTo(1);

    JsonNode c = doc("p01-c01-l01").path("_source");
    assertThat(c.path("pathNames").toString()).isEqualTo("[\"면·라면\",\"라면\",\"봉지라면\"]");
    assertThat(c.path("ancestorIds").toString()).isEqualTo("[\"p01\",\"p01-c01\"]");
    assertThat(c.has("exposed")).isFalse();
    JsonNode m = doc("p01-c01").path("_source");
    assertThat(m.path("filterGroups").get(0).path("name").asString()).isEqualTo("맵기");
    assertThat(m.path("filterGroups").get(0).path("options").get(1).asString()).isEqualTo("매운맛");
    assertThat(doc("p02").path("found").asBoolean()).isTrue();

    // 다른 상품 사건·NODE 사건은 무시, TREE 판 2 → 새 판, p02 지움
    stubTree(null, 2, top, mid, chip); // 판 2 발효 — 사건은 지금 판을 읽는다
    send("ProductVersionPublished", 3, Map.of("productId", "P-1", "version", 3));
    send(
        "CategoryChanged",
        9,
        Map.of("categoryId", "p01", "state", "EFFECTIVE", "version", 9, "scope", "NODE"));
    send("CategoryChanged", 2, tree(2));
    // 소비 그룹 준비가 늦으면(부하 — 2026-11-30 두 서비스 시험 동시 실행 때 한 번) 첫 사건을 놓칠 수 있어 한 번 더 보낸다(멱등 — 같은 판)
    if (!awaitQuietly(() -> !doc("p02").path("found").asBoolean(), 60)) {
      send("CategoryChanged", 2, tree(2));
    }
    await(() -> !doc("p02").path("found").asBoolean(), "판 2 가 p02 를 지움");
    assertThat(doc("p01").path("_source").path("treeVersion").asInt()).isEqualTo(2);
    assertThat(doc("p01").path("_version").asInt()).isEqualTo(2);

    // 옛 판 사건(1)은 아무것도 하지 않는다 — p02 가 되살아나지 않음
    send("CategoryChanged", 1, tree(1));
    Thread.sleep(3000);
    assertThat(doc("p02").path("found").asBoolean()).isFalse();
    assertThat(doc("p01").path("_source").path("treeVersion").asInt()).isEqualTo(2);
  }
}
