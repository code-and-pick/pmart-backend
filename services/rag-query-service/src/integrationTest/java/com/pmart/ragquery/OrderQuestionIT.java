package com.pmart.ragquery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.pmart.common.test.TestJwt;
import com.pmart.common.test.TestJwtConfiguration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 주문 질문(ADR-0103 E-1) — 실제 ES 8.18 의 order-search(search-service 정의 그대로). 범위는 토큰으로만: 고객은 자기 주문·숨기지
 * 않은 것만, CS 는 전체(숨김 포함), MFC 직원은 담당 센터만, 그 밖 역할은 문서로. 답은 정해진 문장 틀, 민감 칸(access)은 응답에 없다. 주문이 없으면
 * 문서로 넘어가고, 주문 색인이 없으면(장애) UNAVAILABLE — 0건으로 바꾸지 않는다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "pmart.rag-query.embedding-url=${vec.url}",
      "pmart.rag-query.orders.enabled=true"
    })
@EnableWireMock(@ConfigureWireMock(name = "vec", baseUrlProperties = "vec.url"))
@Import(TestJwtConfiguration.class)
class OrderQuestionIT {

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

  static {
    ES.start();
    try {
      RestClient es = RestClient.create(esUrl());
      byte[] rag =
          Files.readAllBytes(
              Path.of("../chunking-service/src/main/resources/elasticsearch/rag-chunks-v2.json"));
      for (String a : List.of("rag-customer", "rag-operator")) {
        es.put()
            .uri("/" + a + "-v2")
            .contentType(MediaType.APPLICATION_JSON)
            .body(rag)
            .retrieve()
            .toBodilessEntity();
        alias(es, a + "-v2", a);
      }
      byte[] orders =
          Files.readAllBytes(
              Path.of("../search-service/src/main/resources/elasticsearch/order-search-v1.json"));
      es.put()
          .uri("/order-search-v1")
          .contentType(MediaType.APPLICATION_JSON)
          .body(orders)
          .retrieve()
          .toBodilessEntity();
      alias(es, "order-search-v1", "order-search");
      put(
          es,
          "ORD-A",
          "11111111",
          "CUS-A",
          "MFC-1",
          "IN_DELIVERY",
          "VISIBLE",
          "매운 라면",
          "2026-11-30T09:00:00Z");
      put(
          es,
          "ORD-A2",
          "11112222",
          "CUS-A",
          "MFC-1",
          "COMPLETED",
          "VISIBLE",
          "두부",
          "2026-11-29T09:00:00Z");
      put(
          es,
          "ORD-AH",
          "11113333",
          "CUS-A",
          "MFC-1",
          "COMPLETED",
          "HIDDEN",
          "콩나물",
          "2026-11-28T09:00:00Z");
      put(
          es,
          "ORD-B",
          "22222222",
          "CUS-B",
          "MFC-2",
          "PREPARING",
          "VISIBLE",
          "우유",
          "2026-11-30T08:00:00Z");
      es.post().uri("/_refresh").retrieve().toBodilessEntity();
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static void alias(RestClient es, String index, String alias) {
    es.post()
        .uri("/_aliases")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("actions", List.of(Map.of("add", Map.of("index", index, "alias", alias)))))
        .retrieve()
        .toBodilessEntity();
  }

  static void put(
      RestClient es,
      String id,
      String number,
      String customer,
      String center,
      String status,
      String visibility,
      String product,
      String confirmedAt) {
    String doc =
        """
        {"entityType":"ORDER","entityId":"%s","sourceService":"order-service","schemaVersion":1,
         "orderId":"%s","orderNumber":"%s","mfcId":"%s","status":"%s","statusVersion":3,"baseVersion":1,
         "arrivalWindow":{"start":"2026-11-30T04:00:00Z","end":"2026-11-30T05:00:00Z"},"totalAmount":9900,
         "confirmedAt":"%s","lines":[{"orderLineId":"%s-L1","sku":"E-1","productName":"%s","qty":1,"unitPrice":9900}],
         "access":{"customerId":"%s","centerIds":["%s"]},"visibility":"%s","indexedAt":"2026-11-30T09:30:00Z"}
        """
            .formatted(
                id,
                id,
                number,
                center,
                status,
                confirmedAt,
                id,
                product,
                customer,
                center,
                visibility);
    es.put()
        .uri("/order-search/_doc/" + id)
        .contentType(MediaType.APPLICATION_JSON)
        .body(doc.getBytes(StandardCharsets.UTF_8))
        .retrieve()
        .toBodilessEntity();
  }

  static String esUrl() {
    return "http://" + ES.getHost() + ":" + ES.getMappedPort(9200);
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("pmart.rag-query.elasticsearch-url", OrderQuestionIT::esUrl);
  }

  @LocalServerPort int port;

  @InjectWireMock("vec")
  WireMockServer vec;

  final JsonMapper json = JsonMapper.builder().build();

  @BeforeEach
  void stubs() {
    vec.resetAll();
    // 문서 쪽으로 넘어간 질문 — 벡터도 없음(답변 불가)
    vec.stubFor(
        post(urlPathEqualTo("/api/v1/internal/vector-searches"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        "{\"model\":\"t\",\"version\":\"t\",\"embedMillis\":1,\"hits\":[]}")));
  }

  JsonNode ask(String token, String q) {
    return RestClient.create()
        .post()
        .uri("http://localhost:" + port + "/api/v1/rag-searches")
        .contentType(MediaType.APPLICATION_JSON)
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("X-Source-System", "it")
        .header("Authorization", "Bearer " + token)
        .body(Map.of("question", q))
        .exchange(
            (req, res) -> {
              assertThat(res.getStatusCode().value()).isEqualTo(200);
              return json.readTree(
                  new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8));
            });
  }

  @Test
  void customerSeesOnlyOwnVisibleOrdersWithTemplateAnswer() {
    JsonNode r = ask(TestJwt.customer("CUS-A"), "어제 시킨 라면 언제 와요?");
    assertThat(r.path("exit").asString()).isEqualTo("ORDER");
    assertThat(r.path("orders").path("status").asString()).isEqualTo("READY");
    assertThat(r.path("orders").path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A", "ORD-A2"); // 라면이 맞는 주문이 먼저, 숨긴 주문·남의 주문 없음
    assertThat(r.path("answer").asString())
        .isEqualTo("주문번호 11111111(매운 라면): 배송 중. 도착 예정 11월 30일 13:00~14:00. 최근 주문 2건을 함께 보여 드려요.");
    assertThat(r.path("orders").path("items").get(0).path("statusLabel").asString())
        .isEqualTo("배송 중");
    assertThat(r.toString()).doesNotContain("customerId", "centerIds", "CUS-A", "CUS-B");
    assertThat(r.path("orders").path("asOf").asString()).isEqualTo("2026-11-30T09:30:00Z");

    // 남의 주문번호는 찾지 못한다
    JsonNode other = ask(TestJwt.customer("CUS-A"), "22222222 주문 언제 와요?");
    assertThat(other.path("exit").asString()).isEqualTo("ORDER");
    assertThat(other.path("orders").path("status").asString()).isEqualTo("NO_MATCH");
    assertThat(other.toString()).doesNotContain("우유");
  }

  @Test
  void staffScopeFollowsRoleTable() {
    // 상담원: 숨긴 주문도 번호로 찾는다
    JsonNode cs = ask(TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()), "11113333 주문 상태");
    assertThat(cs.path("orders").path("items").get(0).path("orderId").asString())
        .isEqualTo("ORD-AH");
    // MFC 직원: 담당 센터 주문만
    String worker = TestJwt.operator("w-1", List.of("MFC_WORKER"), List.of("MFC-1"));
    assertThat(ask(worker, "11111111 주문 상태").path("orders").path("status").asString())
        .isEqualTo("READY");
    assertThat(ask(worker, "22222222 주문 상태").path("orders").path("status").asString())
        .isEqualTo("NO_MATCH");
    // 그 밖 역할: 주문을 찾지 않고 문서로
    JsonNode md = ask(TestJwt.operator("md-1", List.of("MD"), List.of("MFC-1")), "11111111 주문 상태");
    assertThat(md.path("exit").asString()).isNotEqualTo("ORDER");
    assertThat(md.path("orders").isMissingNode() || md.path("orders").isNull()).isTrue();
  }

  @Test
  void noOrderFallsBackToDocumentsAndPolicyQuestionsSkipOrders() {
    JsonNode none = ask(TestJwt.customer("CUS-NONE"), "내 주문 언제 와요?");
    assertThat(none.path("exit").asString()).isEqualTo("NO_ANSWER"); // 문서 쪽으로 넘어감
    assertThat(none.path("orders").path("status").asString()).isEqualTo("NO_MATCH");
    JsonNode policy = ask(TestJwt.customer("CUS-A"), "주문 취소는 어떻게 하나요?");
    assertThat(policy.path("exit").asString()).isNotEqualTo("ORDER");
    assertThat(policy.path("orders").isMissingNode() || policy.path("orders").isNull()).isTrue();
  }
}
