package com.pmart.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.EventEnvelopeFixtures;
import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 주문 검색 투영(ADR-0103 C1) — 실제 ES 8.18 + Kafka: order.order.v1 주문 이벤트 → order-search 문서. 늦게 온 확정이 완료를
 * 되돌리지 않고, 민감 필드는 문서에 없으며, 색인은 정의에 없는 필드를 거절한다(strict).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.search.projection.enabled=true",
      "spring.cloud.function.definition=orderSearchEvents",
      "spring.cloud.stream.bindings.orderSearchEvents-in-0.destination=order.order.v1",
      "spring.cloud.stream.bindings.orderSearchEvents-in-0.group=search-projection"
    })
@Import(TestJwtConfiguration.class)
class OrderSearchProjectionIT extends PostgresKafkaContainerSupport {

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
    r.add("pmart.search.elasticsearch-url", OrderSearchProjectionIT::esUrl);
    r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired ObjectMapper mapper;

  RestClient es() {
    return RestClient.builder()
        .baseUrl(esUrl())
        .defaultHeader("Content-Type", "application/json")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  void send(String orderId, String type, long version, Map<String, Object> payload) {
    Map<String, Object> p = new LinkedHashMap<>(payload);
    p.put("orderId", orderId);
    String json =
        EventEnvelopeFixtures.envelope(type)
            .from("order-service")
            .aggregate("Order", orderId, version)
            .occurredAt(Instant.parse("2026-11-30T05:00:00Z").plusSeconds(version))
            .payload(p)
            .buildJson();
    kafka.send("order.order.v1", orderId, json).join();
  }

  JsonNode await(String orderId, Predicate<JsonNode> ok) throws Exception {
    Instant until = Instant.now().plusSeconds(60);
    JsonNode last = null;
    while (Instant.now().isBefore(until)) {
      String body =
          es().get().uri("/order-search/_doc/{id}", orderId).retrieve().body(String.class);
      if (body != null) {
        last = mapper.readTree(body);
        if (last.path("found").asBoolean() && ok.test(last.path("_source"))) {
          return last.path("_source");
        }
      }
      Thread.sleep(300);
    }
    throw new AssertionError("시간 안에 맞춰지지 않음: " + last);
  }

  static Map<String, Object> confirmed() {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderVersion", 1);
    p.put("orderNumber", "87654321");
    p.put("accountId", "CUS-IT");
    p.put("mfcId", "MFC-BJG-01");
    p.put("totalAmount", 9900);
    p.put(
        "lines",
        List.of(
            Map.of(
                "orderLineId",
                "L1",
                "sku",
                "SKU-1",
                "productName",
                "매운 라면",
                "qty",
                1,
                "unitPrice",
                9900)));
    p.put("deliveryNote", "비밀번호 1234"); // 들어와도 문서로 옮기지 않는다
    return p;
  }

  @Test
  void orderEventsBecomeASearchDocumentAndLateEventsDoNotRollBack() throws Exception {
    send("ORD-IT-1", "OrderConfirmed", 1, confirmed());
    JsonNode d = await("ORD-IT-1", s -> "CONFIRMED".equals(s.path("status").asString()));
    assertThat(d.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(d.path("access").path("customerId").asString()).isEqualTo("CUS-IT");
    assertThat(d.toString()).doesNotContain("비밀번호 1234");

    send("ORD-IT-1", "OrderCompleted", 5, Map.of("completedAt", "2026-11-30T08:00:00Z"));
    await("ORD-IT-1", s -> "COMPLETED".equals(s.path("status").asString()));
    // 늦게 온 준비 시작(v2)은 완료를 되돌리지 않는다
    send("ORD-IT-1", "OrderPreparationStarted", 2, Map.of("startedAt", "2026-11-30T05:10:00Z"));
    JsonNode after = await("ORD-IT-1", s -> s.hasNonNull("preparationStartedAt"));
    assertThat(after.path("status").asString()).isEqualTo("COMPLETED");

    // 주인을 모르는 주문(확정이 보존 기간 밖) — 숨김
    send("ORD-IT-2", "OrderCompleted", 3, Map.of("completedAt", "2026-11-30T08:00:00Z"));
    assertThat(await("ORD-IT-2", s -> s.has("status")).path("visibility").asString())
        .isEqualTo("PENDING_OWNER");

    // 상품명은 한국어 형태소로 찾힌다(질문 경로가 쓸 모양 — 범위 필터 함께)
    String q =
        "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"access.customerId\":\"CUS-IT\"}},{\"term\":{\"visibility\":\"VISIBLE\"}}],"
            + "\"must\":[{\"nested\":{\"path\":\"lines\",\"query\":{\"match\":{\"lines.productName\":\"라면\"}}}}]}}}";
    es().post().uri("/order-search/_refresh").retrieve().toBodilessEntity();
    JsonNode hits =
        mapper.readTree(
            es().post()
                .uri("/order-search/_search")
                .body(q.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .retrieve()
                .body(String.class));
    assertThat(hits.path("hits").path("total").path("value").asInt()).isEqualTo(1);

    // 정의에 없는 필드(예: 받는 사람 이름)는 색인이 거절한다(strict)
    int code =
        es().put()
            .uri("/order-search/_doc/X")
            .body(
                "{\"orderId\":\"X\",\"receiverName\":\"홍길동\"}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8))
            .retrieve()
            .toBodilessEntity()
            .getStatusCode()
            .value();
    assertThat(code).isEqualTo(400);
  }
}
