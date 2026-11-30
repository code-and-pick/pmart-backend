package com.pmart.search;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.pmart.common.test.EventEnvelopeFixtures;
import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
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
 * 판매 가능 사본(상품 검색 ES First 단계 2, IV-11) — 실제 ES + PostgreSQL + Kafka, mfc-inventory 내보내기는 WireMock.
 * SkuAvailabilityChanged 가 문서를 만들고, 같은 토픽의 다른 재고 사건은 무시하며, 옛 버전 사건·백필은 더 새 값을 되돌리지 않고, 백필은 두 쪽을 넘겨
 * 나머지를 채우며, 다시 돌리면 바꾸는 문서가 없다. 판정 불가(null)는 null 그대로.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.search.projection.enabled=true",
      "pmart.search.projection.backfill.page-size=2",
      "pmart.search.projection.backfill.pause=PT0.05S",
      "spring.cloud.function.definition=availabilityEvents",
      "spring.cloud.stream.bindings.availabilityEvents-in-0.destination=mfc.inventory.v1",
      "spring.cloud.stream.bindings.availabilityEvents-in-0.group=search-availability-it"
    })
@EnableWireMock(
    @ConfigureWireMock(
        name = "inventory",
        baseUrlProperties = {"pmart.search.projection.availability.inventory-base-url"}))
@Import(TestJwtConfiguration.class)
class AvailabilityProjectionIT extends PostgresKafkaContainerSupport {

  static final String MFC = "MFC-BJG-01";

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
    r.add("pmart.search.elasticsearch-url", AvailabilityProjectionIT::esUrl);
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  @InjectWireMock("inventory")
  WireMockServer inventory;

  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired ObjectMapper mapper;
  @Autowired io.micrometer.core.instrument.MeterRegistry meters;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  RestClient es() {
    return RestClient.builder()
        .baseUrl(esUrl())
        .defaultHeader("Content-Type", "application/json")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  RestClient self() {
    return RestClient.builder()
        .baseUrl("http://localhost:" + port + "/api/v1")
        .defaultHeader("X-Source-System", "availability-it")
        .defaultHeader("Content-Type", "application/json")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  JsonNode doc(String sku) {
    return mapper
        .readTree(
            es().get()
                .uri("/sku-availability/_doc/{id}", MFC + ":" + sku)
                .retrieve()
                .body(String.class))
        .path("_source");
  }

  void send(String type, String sku, long version, Map<String, Object> payload) {
    String ev =
        EventEnvelopeFixtures.envelope(type)
            .from("mfc-inventory-service")
            .aggregate("SkuAvailability", MFC + ":" + sku, version)
            .payload(payload)
            .buildJson();
    kafka.send("mfc.inventory.v1", MFC + ":" + sku, ev).join();
  }

  void changed(String sku, long version, int available, Integer shippable) {
    Map<String, Object> p = new HashMap<>();
    p.put("mfcId", MFC);
    p.put("sku", sku);
    p.put("productId", "P-" + sku);
    p.put("availableQty", available);
    p.put("shippableAvailableQty", shippable);
    p.put("handlingEnabled", true);
    p.put("version", version);
    p.put("changedAt", "2026-11-30T12:00:00Z");
    send("SkuAvailabilityChanged", sku, version, p);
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

  static String item(String sku, int available, String shippable, long version) {
    return """
        {"sku":"%s","productId":"P-%s","availableQty":%d,"shippableAvailableQty":%s,
         "handlingEnabled":true,"version":%d,"changedAt":"2026-11-30T11:00:00Z"}
        """
        .formatted(sku, sku, available, shippable, version);
  }

  void stubPages() {
    inventory.stubFor(
        get(urlPathEqualTo("/api/v1/internal/availability-exports"))
            .withQueryParam("mfcId", equalTo(MFC))
            .withQueryParam("after", absent())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"mfcId\":\""
                            + MFC
                            + "\",\"items\":["
                            + item("E-00000001", 7, "3", 4)
                            + ","
                            + item("E-00000002", 0, "null", 2)
                            + "],\"nextCursor\":\"E-00000002\"}")));
    inventory.stubFor(
        get(urlPathEqualTo("/api/v1/internal/availability-exports"))
            .withQueryParam("mfcId", equalTo(MFC))
            .withQueryParam("after", equalTo("E-00000002"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"mfcId\":\""
                            + MFC
                            + "\",\"items\":["
                            + item("E-00000003", 9, "9", 3)
                            + "],\"nextCursor\":null}")));
  }

  JsonNode runUntilDone() throws Exception {
    var started =
        self()
            .post()
            .uri("/internal/search-backfills/availability")
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
            .body("{\"mfcIds\":[\"" + MFC + "\"]}")
            .retrieve()
            .toEntity(String.class);
    assertThat(started.getStatusCode().value()).as(started.getBody()).isEqualTo(202);
    String runId = mapper.readTree(started.getBody()).path("runId").asString();
    Instant until = Instant.now().plusSeconds(60);
    JsonNode r = null;
    while (Instant.now().isBefore(until)) {
      r =
          mapper.readTree(
              self()
                  .get()
                  .uri("/internal/search-backfills/availability/{id}", runId)
                  .retrieve()
                  .body(String.class));
      if (!"RUNNING".equals(r.path("state").asString())) {
        return r;
      }
      Thread.sleep(200);
    }
    throw new AssertionError("백필이 끝나지 않음: " + r);
  }

  @Test
  void eventsAndBackfillKeepTheNewestVersionPerCenterSku() throws Exception {
    // 사건이 먼저 더 새 값(v6)을 준다 — 내보내기 v4 가 되돌리면 안 된다
    changed("E-00000001", 6, 2, 1);
    // 같은 토픽의 다른 재고 사건은 무시
    send("InventorySnapshotPublished", "E-00000009", 1, Map.of("centerId", MFC));
    await(() -> doc("E-00000001").path("version").asInt() == 6, "사건 v6");

    // 옛 사건(v5)은 되돌리지 않는다
    changed("E-00000001", 5, 99, 99);
    changed("E-00000003", 1, 1, 1); // 뒤에 오는 사건 — 다음 쪽(v3)이 덮는다
    await(() -> doc("E-00000003").path("version").asInt() == 1, "사건 E-3 v1");
    assertThat(doc("E-00000001").path("availableQty").asInt()).isEqualTo(2);

    stubPages();
    JsonNode run = runUntilDone();
    assertThat(run.path("state").asString()).as(run.toString()).isEqualTo("DONE");
    assertThat(run.path("source").asString()).isEqualTo("AVAILABILITY");
    assertThat(run.path("pages").asInt()).isEqualTo(2);
    assertThat(run.path("items").asInt()).isEqualTo(3);
    assertThat(run.path("written").asInt()).isEqualTo(2); // E-1 은 사건이 더 새로움

    JsonNode a = doc("E-00000001");
    assertThat(a.path("version").asInt()).isEqualTo(6);
    assertThat(a.path("shippableAvailableQty").asInt()).isEqualTo(1);
    JsonNode b = doc("E-00000002");
    assertThat(b.path("availableQty").asInt()).isZero();
    assertThat(b.path("shippableAvailableQty").isNull()).isTrue(); // 판정 불가 그대로
    assertThat(b.path("productId").asString()).isEqualTo("P-E-00000002");
    JsonNode c = doc("E-00000003");
    assertThat(c.path("version").asInt()).isEqualTo(3);
    assertThat(c.path("availableQty").asInt()).isEqualTo(9);
    assertThat(
            es().get()
                .uri("/sku-availability/_doc/{id}", MFC + ":E-00000009")
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(404);

    // 확인 신호(최신성): 센터 문서 하나, 옛 신호는 덮지 않음
    send(
        "SkuAvailabilityCheckpoint",
        "E-00000000",
        2,
        Map.of(
            "mfcId", MFC, "checkedAt", "2026-11-30T12:00:30Z", "skuCount", 505, "changedCount", 0));
    await(
        () -> "2026-11-30T12:00:30Z".equals(doc("_checkpoint").path("changedAt").asString()),
        "확인 신호");
    send(
        "SkuAvailabilityCheckpoint",
        "E-00000000",
        1,
        Map.of(
            "mfcId", MFC, "checkedAt", "2026-11-30T12:00:00Z", "skuCount", 505, "changedCount", 0));
    Thread.sleep(2000);
    assertThat(doc("_checkpoint").path("changedAt").asString()).isEqualTo("2026-11-30T12:00:30Z");
    // 관측: 센터별 마지막 확인 신호로부터 지난 초(옛 신호가 와도 줄지 않음)
    var age = meters.find("pmart.search.availability.checkpoint.age").tag("mfcId", MFC).gauge();
    assertThat(age).as("확인 신호 지표").isNotNull();
    assertThat(age.value()).isGreaterThan(0);

    JsonNode again = runUntilDone();
    assertThat(again.path("state").asString()).isEqualTo("DONE");
    assertThat(again.path("written").asInt()).isZero();
  }
}
