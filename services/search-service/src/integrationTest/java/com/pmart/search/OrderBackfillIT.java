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
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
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
 * 주문 검색 백필(ADR-0103 D-1) — 실제 ES + PostgreSQL + Kafka, order-service 내보내기는 WireMock. 두 쪽을 넘겨 문서를
 * 만들고(실행 기록 DONE·수), 이벤트가 먼저 준 더 새 상태는 백필이 되돌리지 않으며, 숨김은 HIDDEN, 다시 돌려도 바꾸는 문서가 없다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.search.projection.enabled=true",
      "pmart.search.projection.backfill.page-size=2",
      "pmart.search.projection.backfill.pause=PT0.05S",
      "spring.cloud.function.definition=orderSearchEvents",
      "spring.cloud.stream.bindings.orderSearchEvents-in-0.destination=order.order.v1",
      "spring.cloud.stream.bindings.orderSearchEvents-in-0.group=search-backfill-it"
    })
@EnableWireMock(
    @ConfigureWireMock(
        name = "order",
        baseUrlProperties = {
          "pmart.search.projection.backfill.order-base-url",
          "pmart.search.projection.claims.claim-base-url" // 클레임 내보내기도 같은 가짜 서버(2026-12-01)
        }))
@Import(TestJwtConfiguration.class)
class OrderBackfillIT extends PostgresKafkaContainerSupport {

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
    r.add("pmart.search.elasticsearch-url", OrderBackfillIT::esUrl);
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  @InjectWireMock("order")
  WireMockServer order;

  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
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
        .defaultHeader("X-Source-System", "backfill-it")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  static String item(String id, String status, int version, boolean hidden) {
    return """
        {"orderId":"%s","orderNumber":"1%s","accountId":"CUS-BF","mfcId":"MFC-BJG-01","status":"%s",
         "version":%d,"deliveryMode":"SINGLE","arrivalWindow":{"date":"2026-11-20","start":"13:00","end":"24:00"},
         "itemAmount":9900,"deliveryTip":0,"bagFee":100,"totalAmount":10000,"paymentAttemptId":"PAY-%s",
         "confirmedAt":"2026-11-20T03:00:00Z","hidden":%s,"hiddenAt":%s,"deliveryIds":["DLV-%s"],
         "lines":[{"orderLineId":"%s-L1","sku":"E-1","productId":"P-1","productName":"매운 라면","quantity":2,
          "unitPrice":4950,"lineAmount":9900,"originalQty":2,"unfulfilledQty":0,"handedOverQty":2,
          "cancelledBeforeShipQty":0,"deliveredQty":2,"returnedQty":0,"reshippedQty":0}]}
        """
        .formatted(
            id,
            id.replaceAll("\\D", "").substring(0, 7),
            status,
            version,
            id,
            hidden,
            hidden ? "\"2026-11-21T00:00:00Z\"" : "null",
            id,
            id);
  }

  void stubPages() {
    order.stubFor(
        get(urlPathEqualTo("/api/v1/internal/order-search-exports"))
            .withQueryParam("after", absent())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"items\":["
                            + item("ORD-1000001", "COMPLETED", 4, false)
                            + ","
                            + item("ORD-1000002", "COMPLETED", 4, true)
                            + "],\"nextCursor\":\"ORD-1000002\",\"asOf\":\"2026-11-30T09:00:00Z\"}")));
    order.stubFor(
        get(urlPathEqualTo("/api/v1/internal/order-search-exports"))
            .withQueryParam("after", equalTo("ORD-1000002"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"items\":["
                            + item("ORD-1000003", "PREPARING", 2, false)
                            + "],\"nextCursor\":null,\"asOf\":\"2026-11-30T09:00:01Z\"}")));
  }

  JsonNode runUntilDone() throws Exception {
    return runUntilDone("orders");
  }

  JsonNode runUntilDone(String kind) throws Exception {
    var started =
        self()
            .post()
            .uri("/internal/search-backfills/" + kind)
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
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
                  .uri("/internal/search-backfills/" + kind + "/{id}", runId)
                  .retrieve()
                  .body(String.class));
      if (!"RUNNING".equals(r.path("state").asString())) {
        return r;
      }
      Thread.sleep(200);
    }
    throw new AssertionError("백필이 끝나지 않음: " + r);
  }

  JsonNode doc(String id) throws Exception {
    return mapper
        .readTree(es().get().uri("/order-search/_doc/{id}", id).retrieve().body(String.class))
        .path("_source");
  }

  @Test
  void backfillFillsOldOrdersWithoutRollingBackNewerEvents() throws Exception {
    stubPages();
    // ORD-1000003 은 이벤트가 먼저 더 새 상태(v5 COMPLETED)를 줬다 — 내보내기 v2 PREPARING 이 되돌리면 안 된다
    String ev =
        EventEnvelopeFixtures.envelope("OrderStatusChanged")
            .from("order-service")
            .aggregate("Order", "ORD-1000003", 5)
            .payload(
                Map.of(
                    "orderId", "ORD-1000003",
                    "orderVersion", 5,
                    "status", "COMPLETED",
                    "previousStatus", "IN_DELIVERY",
                    "changedAt", "2026-11-30T08:00:00Z"))
            .buildJson();
    kafka.send("order.order.v1", "ORD-1000003", ev).join();
    Instant until = Instant.now().plusSeconds(60);
    while (Instant.now().isBefore(until)
        && !"COMPLETED".equals(doc("ORD-1000003").path("status").asString())) {
      Thread.sleep(300);
    }

    JsonNode run = runUntilDone();
    assertThat(run.path("state").asString()).as(run.toString()).isEqualTo("DONE");
    assertThat(run.path("pages").asInt()).isEqualTo(2);
    assertThat(run.path("items").asInt()).isEqualTo(3);

    JsonNode a = doc("ORD-1000001");
    assertThat(a.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(a.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(a.path("access").path("customerId").asString()).isEqualTo("CUS-BF");
    assertThat(a.path("arrivalWindow").path("start").asString()).isEqualTo("2026-11-20T04:00:00Z");
    assertThat(a.path("arrivalWindow").path("end").asString()).isEqualTo("2026-11-20T15:00:00Z");
    assertThat(a.path("lines").get(0).path("deliveredQty").asInt()).isEqualTo(2);
    assertThat(a.path("links").path("deliveryIds").get(0).asString()).isEqualTo("DLV-ORD-1000001");
    assertThat(doc("ORD-1000002").path("visibility").asString()).isEqualTo("HIDDEN");
    JsonNode c = doc("ORD-1000003");
    assertThat(c.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(c.path("statusVersion").asInt()).isEqualTo(5);
    assertThat(c.path("orderNumber").asString()).isNotBlank(); // 기본 정보는 백필이 채움

    // 한 번 더 — 이미 같은 버전이라 바꾸는 문서 없음
    JsonNode again = runUntilDone();
    assertThat(again.path("state").asString()).isEqualTo("DONE");
    assertThat(again.path("written").asInt()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM search_backfill_run WHERE state = 'DONE'", Integer.class))
        .isGreaterThanOrEqualTo(2);
  }

  static String claim(String id, String orderId, int version) {
    return """
        {"claimId":"%s","claimSeq":1,"orderId":"%s","type":"RETURN","state":"REQUESTED","reason":"DEFECT",
         "version":%d,"openedAt":"2026-11-30T01:00:00Z","returnDeadlineAt":"2026-12-07T01:00:00Z",
         "refundState":"NONE","lines":[{"orderLineId":"%s-L1","sku":"E-1","productName":"매운 라면",
         "requestedQty":1,"decision":"PENDING"}]}
        """
        .formatted(id, orderId, version, orderId);
  }

  @Autowired com.pmart.search.projection.ClaimSearchProjection claims;

  JsonNode claimDoc(String id) throws Exception {
    return mapper
        .readTree(es().get().uri("/claim-search/_doc/{id}", id).retrieve().body(String.class))
        .path("_source");
  }

  /**
   * 클레임 검색 백필(2026-12-01 지시서 1011 클레임 연결): 주문 사본이 있으면 고객 범위를 이어 VISIBLE, 숨긴 주문이면 HIDDEN, 주문 사본이 없으면
   * PENDING_LINK(고객에게 안 보임) — 주문 사본이 생긴 뒤 다시 맞추기가 잇는다. 다시 돌려도 바꾸는 문서 없음.
   */
  @Test
  void claimBackfillLinksClaimsToOrderCopies() throws Exception {
    stubPages();
    assertThat(runUntilDone().path("state").asString()).isEqualTo("DONE");
    order.stubFor(
        get(urlPathEqualTo("/api/v1/internal/claim-search-exports"))
            .withQueryParam("after", absent())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"items\":["
                            + claim("CLM-1", "ORD-1000001", 2)
                            + ","
                            + claim("CLM-2", "ORD-1000002", 1)
                            + "],\"nextCursor\":\"CLM-2\",\"asOf\":\"2026-12-01T09:00:00Z\"}")));
    order.stubFor(
        get(urlPathEqualTo("/api/v1/internal/claim-search-exports"))
            .withQueryParam("after", equalTo("CLM-2"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json; charset=utf-8")
                    .withBody(
                        "{\"items\":["
                            + claim("CLM-3", "ORD-9999999", 1)
                            + "],\"nextCursor\":null,\"asOf\":\"2026-12-01T09:00:01Z\"}")));
    JsonNode run = runUntilDone("claims");
    assertThat(run.path("state").asString()).as(run.toString()).isEqualTo("DONE");
    assertThat(run.path("items").asInt()).isEqualTo(3);

    JsonNode one = claimDoc("CLM-1");
    assertThat(one.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(one.path("access").path("customerId").asString()).isEqualTo("CUS-BF");
    assertThat(one.path("orderNumber").asString()).isNotBlank();
    assertThat(one.path("returnDeadlineAt").asString()).isEqualTo("2026-12-07T01:00:00Z");
    assertThat(claimDoc("CLM-2").path("visibility").asString()).isEqualTo("HIDDEN");
    JsonNode waiting = claimDoc("CLM-3");
    assertThat(waiting.path("visibility").asString()).isEqualTo("PENDING_LINK");
    assertThat(waiting.path("access").has("customerId")).isFalse();

    // 주문 사본이 나중에 생기면 다시 맞추기가 잇는다
    es().put()
        .uri("/order-search/_doc/ORD-9999999?refresh=true")
        .body(
            "{\"orderId\":\"ORD-9999999\",\"visibility\":\"VISIBLE\","
                + "\"access\":{\"customerId\":\"CUS-LATE\",\"centerIds\":[\"MFC-BJG-01\"]}}")
        .retrieve()
        .toBodilessEntity();
    es().post().uri("/claim-search/_refresh").retrieve().toBodilessEntity();
    assertThat(claims.relink(50)).isEqualTo(1);
    JsonNode linked = claimDoc("CLM-3");
    assertThat(linked.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(linked.path("access").path("customerId").asString()).isEqualTo("CUS-LATE");

    assertThat(runUntilDone("claims").path("written").asInt()).isZero();
  }
}
