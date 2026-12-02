package com.pmart.hybridquery;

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
      "pmart.messaging.domain=rag", // 시험 도우미(common-test)가 메시징을 끌어온다 — rag-query 운영에는 없음
      "pmart.rag-query.embedding-url=${vec.url}",
      "pmart.rag-query.orders.enabled=true"
    })
@EnableWireMock(@ConfigureWireMock(name = "vec", baseUrlProperties = "vec.url"))
@Import(TestJwtConfiguration.class)
class OrderQuestionIT extends com.pmart.common.test.PostgresContainerSupport {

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
      // 클레임 사본(2026-12-01 지시서 1011 클레임 연결) — CUS-A 반품(ORD-A2, VISIBLE), CUS-A 주문과 아직 안 이어진
      // 것(PENDING_LINK),
      // CUS-B 취소
      es.put()
          .uri("/claim-search-v1")
          .contentType(MediaType.APPLICATION_JSON)
          .body(
              Files.readAllBytes(
                  Path.of(
                      "../search-service/src/main/resources/elasticsearch/claim-search-v1.json")))
          .retrieve()
          .toBodilessEntity();
      alias(es, "claim-search-v1", "claim-search");
      claimDoc(
          es,
          "CLM-A2",
          "ORD-A2",
          "11112222",
          "RETURN",
          "IN_PROGRESS",
          "CUS-A",
          "VISIBLE",
          "2026-11-30T05:00:00Z");
      claimDoc(
          es,
          "CLM-AX",
          "ORD-AX",
          null,
          "RETURN",
          "OPENED",
          null,
          "PENDING_LINK",
          "2026-11-30T06:00:00Z");
      claimDoc(
          es,
          "CLM-B",
          "ORD-B",
          "22222222",
          "CANCEL",
          "CLOSED",
          "CUS-B",
          "VISIBLE",
          "2026-11-30T07:00:00Z");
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
      // 고객 FAQ 조각(BR-115 ③) — 주문·취소와 겹치지 않는 주제(기존 문서 질문 시험에 영향 없게)
      faq(
          es,
          "customer/faq/20-gift-wrap.md",
          "선물 포장",
          "선물 포장을 할 수 있나요? [확정 정책]",
          0,
          "**선물 포장은 지금 제공하지 않아요.** 받는 분 주소로 보내기만 할 수 있어요.");
      faq(
          es,
          "customer/faq/20-gift-wrap.md",
          "선물 포장",
          "카드 문구를 넣을 수 있나요? [채택 설계]",
          1,
          "배송 요청 사항에 짧게 적어 주시면 라이더가 전해 드려요.");
      faq(es, "customer/faq/21-point.md", "적립금", "적립금은 언제 쌓여요? [확정 정책]", 0, "배송 완료 뒤 7일이 지나면 쌓여요.");
      op(
          es,
          "operator/backoffice/05-cs.md",
          "제15조 본인 확인",
          "상담 본인 확인 순서: 주문 확인 문의는 주문자 이름과 연락처 뒷자리로 본인 확인 질문을 한다.");
      op(
          es,
          "operator/commerce/04-cancel.md",
          "제3조 고객센터 대리 취소",
          "고객센터 주문 취소 가능 시점: 상품준비 전에는 상담원이 대리 취소할 수 있다.");
      op(es, "operator/commerce/04-cancel.md", "제4조 예약 시간 변경", "예약 시간 변경은 상품준비 전까지 된다.");
      op(
          es,
          "operator/commerce/09-delivery.md",
          "제2조 배송 중 지연",
          "배송 중 지연 신고와 취소 불가: 배송 중에는 취소할 수 없고 지연 신고를 받는다.");
      es.post().uri("/_refresh").retrieve().toBodilessEntity();
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static void claimDoc(
      RestClient es,
      String id,
      String orderId,
      String number,
      String type,
      String state,
      String customer,
      String visibility,
      String openedAt) {
    String access =
        customer == null
            ? "{\"centerIds\":[]}"
            : "{\"customerId\":\"" + customer + "\",\"centerIds\":[\"MFC-1\"]}";
    String doc =
        """
        {"claimId":"%s","claimSeq":1,"orderId":"%s",%s"type":"%s","state":"%s","reason":"DEFECT","version":2,
         "openedAt":"%s","returnDeadlineAt":"2026-12-07T05:00:00Z","refundState":"IN_PROGRESS",
         "lines":[{"orderLineId":"%s-L1","sku":"E-1","productName":"두부","requestedQty":1,"decision":"APPROVED"}],
         "access":%s,"linked":%s,"visibility":"%s","indexedAt":"2026-11-30T09:40:00Z"}
        """
            .formatted(
                id,
                orderId,
                number == null ? "" : "\"orderNumber\":\"" + number + "\",",
                type,
                state,
                openedAt,
                orderId,
                access,
                customer != null,
                visibility);
    es.put()
        .uri("/claim-search/_doc/" + id + "?refresh=true")
        .contentType(MediaType.APPLICATION_JSON)
        .body(doc.getBytes(StandardCharsets.UTF_8))
        .retrieve()
        .toBodilessEntity();
  }

  static void faq(
      RestClient es, String docId, String title, String heading, int ordinal, String content) {
    Map<String, Object> d = new java.util.LinkedHashMap<>();
    d.put("chunkId", Integer.toHexString((docId + heading).hashCode()));
    d.put("documentId", docId);
    d.put("accessScope", "CUSTOMER");
    d.put("documentType", "FAQ");
    d.put("title", title);
    d.put("heading", heading);
    d.put("sectionPath", title + " > " + heading);
    d.put("ordinal", ordinal);
    d.put("content", content);
    d.put("status", "ACTIVE");
    es.put()
        .uri("/rag-customer/_doc/{id}", d.get("chunkId"))
        .contentType(MediaType.APPLICATION_JSON)
        .body(d)
        .retrieve()
        .toBodilessEntity();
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

  /**
   * 내 주문 목록(지시서 1011 §6.1 ORDER_LIST): 본인·숨기지 않은 주문만, 상태·기간 조건을 질문에서 바꿔 걸고, 0건은 정상 빈 목록(문서로 넘기지
   * 않음).
   */
  @Test
  void customerOrderListWithConditions() {
    JsonNode all = ask(TestJwt.customer("CUS-A"), "내 주문 목록 보여줘");
    assertThat(all.path("exit").asString()).isEqualTo("ORDER");
    assertThat(all.path("orders").path("status").asString()).isEqualTo("READY");
    assertThat(all.path("orders").path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A", "ORD-A2"); // 최근 확정 순, 숨긴 주문·남의 주문 없음
    assertThat(all.path("answer").asString()).isEqualTo("주문 2건을 최근 순으로 보여 드려요.");

    JsonNode done = ask(TestJwt.customer("CUS-A"), "배송 완료된 주문 내역");
    assertThat(done.path("orders").path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A2");

    // 0건 — 정상 빈 목록(문서 검색으로 넘기지 않고, 주문번호를 묻지 않는다)
    JsonNode cancelled = ask(TestJwt.customer("CUS-A"), "지난달 취소된 주문");
    assertThat(cancelled.path("exit").asString()).isEqualTo("ORDER");
    assertThat(cancelled.path("orders").path("status").asString()).isEqualTo("READY");
    assertThat(cancelled.path("orders").path("items").size()).isZero();
    assertThat(cancelled.path("answer").asString()).isEqualTo("지난달 · 취소 주문이 없어요.");
    assertThat(cancelled.toString()).doesNotContain("우유", "CUS-B");
  }

  /** BR-115 ③ 고객 FAQ — 옛 customer-assistant 와 같은 모양(분류·태그 뗀 질문·안정된 faqId·검색·분류별 수), 고객만. */
  @Test
  void customerFaqListAndDetail() {
    RestClient api =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    java.util.function.BiFunction<String, String, org.springframework.http.ResponseEntity<String>>
        get =
            (path, token) ->
                api.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .retrieve()
                    .toEntity(String.class);
    String customer = TestJwt.customer("CUS-A");
    var all = get.apply("/rag-faqs", customer);
    assertThat(all.getStatusCode().value()).as(all.getBody()).isEqualTo(200);
    JsonNode l = json.readTree(all.getBody());
    assertThat(l.path("items").size()).isEqualTo(3);
    JsonNode first = l.path("items").get(0);
    assertThat(first.path("category").asString()).isEqualTo("gift-wrap");
    assertThat(first.path("categoryTitle").asString()).isEqualTo("선물 포장");
    assertThat(first.path("question").asString()).isEqualTo("선물 포장을 할 수 있나요?"); // 태그 뗌
    assertThat(first.path("faqId").asString()).matches("gift-wrap-[0-9a-f]{10}");
    assertThat(l.path("categories").toString()).contains("\"count\":2").contains("\"point\"");
    // 검색(굵게 표시 빼고)·분류
    assertThat(
            json.readTree(get.apply("/rag-faqs?q=제공하지 않아요", customer).getBody())
                .path("items")
                .size())
        .isEqualTo(1);
    JsonNode point = json.readTree(get.apply("/rag-faqs?category=point", customer).getBody());
    assertThat(point.path("items").size()).isEqualTo(1);
    assertThat(point.path("categories").size()).isEqualTo(2); // 분류 목록은 거르기와 무관
    // 한 항목·없는 항목·직원은 403
    var one = get.apply("/rag-faqs/" + first.path("faqId").asString(), customer);
    assertThat(json.readTree(one.getBody()).path("answer").asString())
        .contains("선물 포장은 지금 제공하지 않아요");
    assertThat(get.apply("/rag-faqs/gift-wrap-0000000000", customer).getStatusCode().value())
        .isEqualTo(404);
    assertThat(
            get.apply("/rag-faqs", TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()))
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }

  /** BR-115 ⑦ 고객 최근 주문 — 본인·숨긴 주문 제외·최근 확정 순·상태 문구·개수, 직원은 403. */
  @Test
  void customerRecentOrders() {
    RestClient api =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    java.util.function.BiFunction<String, String, org.springframework.http.ResponseEntity<String>>
        get =
            (path, token) ->
                api.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .retrieve()
                    .toEntity(String.class);
    var r = get.apply("/rag-recent-orders", TestJwt.customer("CUS-A"));
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    JsonNode items = json.readTree(r.getBody()).path("items");
    assertThat(items.size()).isEqualTo(2); // 숨긴 ORD-AH 빠짐, 다른 고객 ORD-B 없음
    assertThat(items.get(0).path("orderId").asString()).isEqualTo("ORD-A");
    assertThat(items.get(0).path("orderNumber").asString()).isEqualTo("11111111");
    assertThat(items.get(0).path("status").asString()).isEqualTo("IN_DELIVERY");
    assertThat(items.get(0).path("statusLabel").asString()).isNotBlank().isNotEqualTo("확인 중");
    assertThat(items.get(0).path("arrivalWindow").path("start").asString()).isEqualTo("13:00");
    assertThat(items.get(1).path("orderId").asString()).isEqualTo("ORD-A2");
    assertThat(
            json.readTree(
                    get.apply("/rag-recent-orders?size=1", TestJwt.customer("CUS-A")).getBody())
                .path("items")
                .size())
        .isEqualTo(1);
    assertThat(
            get.apply(
                    "/rag-recent-orders", TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()))
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }

  /** BR-115 ④ FAQ 답 의견 — 한 고객 한 FAQ 하나(마지막 값), myFeedback, 운영 집계(수정 필요 많은 순), 고객·직원 권한. */
  @Test
  void faqFeedbackLastValueWinsAndOperatorsSeeStats() {
    RestClient api =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    String a = TestJwt.customer("CUS-FB-A");
    String b = TestJwt.customer("CUS-FB-B");
    String faqId =
        json.readTree(
                api.get()
                    .uri("/rag-faqs?category=point")
                    .header("Authorization", "Bearer " + a)
                    .retrieve()
                    .body(String.class))
            .path("items")
            .get(0)
            .path("faqId")
            .asString();
    java.util.function.BiFunction<String, Boolean, org.springframework.http.ResponseEntity<String>>
        send =
            (token, helpful) ->
                api.post()
                    .uri("/rag-faqs/{id}/feedback", faqId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + token)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .header("X-Source-System", "it")
                    .body(Map.of("helpful", helpful))
                    .retrieve()
                    .toEntity(String.class);
    assertThat(send.apply(a, true).getStatusCode().value()).isEqualTo(200);
    assertThat(send.apply(a, false).getStatusCode().value()).isEqualTo(200); // 마지막 값으로
    assertThat(send.apply(b, false).getStatusCode().value()).isEqualTo(200);
    JsonNode mine =
        json.readTree(
            api.get()
                .uri("/rag-faqs/{id}", faqId)
                .header("Authorization", "Bearer " + a)
                .retrieve()
                .body(String.class));
    assertThat(mine.path("myFeedback").asBoolean(true)).isFalse();
    JsonNode stats =
        json.readTree(
            api.get()
                .uri("/rag-faq-feedback")
                .header(
                    "Authorization",
                    "Bearer " + TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()))
                .retrieve()
                .body(String.class));
    JsonNode row = stats.path("items").get(0);
    assertThat(row.path("faqId").asString()).isEqualTo(faqId);
    assertThat(row.path("notHelpfulCount").asInt()).isEqualTo(2);
    assertThat(row.path("helpfulCount").asInt()).isZero();
    assertThat(row.path("question").asString()).isEqualTo("적립금은 언제 쌓여요?");
    // 없는 FAQ 404, 직원이 의견 403, 고객이 집계 403
    assertThat(
            api.post()
                .uri("/rag-faqs/point-0000000000/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + a)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("X-Source-System", "it")
                .body(Map.of("helpful", true))
                .retrieve()
                .toEntity(String.class)
                .getStatusCode()
                .value())
        .isEqualTo(404);
    assertThat(
            api.get()
                .uri("/rag-faq-feedback")
                .header("Authorization", "Bearer " + a)
                .retrieve()
                .toEntity(String.class)
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }

  @org.springframework.beans.factory.annotation.Autowired
  org.springframework.jdbc.core.JdbcTemplate jdbc;

  @org.springframework.beans.factory.annotation.Autowired
  com.pmart.hybridquery.application.ChatHistory chatHistory;

  JsonNode askIn(String token, String q, String sessionId, List<String> previous) {
    Map<String, Object> body = new java.util.HashMap<>();
    body.put("question", q);
    body.put("sessionId", sessionId);
    body.put("previousQuestions", previous);
    return RestClient.create()
        .post()
        .uri("http://localhost:" + port + "/api/v1/rag-searches")
        .contentType(MediaType.APPLICATION_JSON)
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("X-Source-System", "it")
        .header("Authorization", "Bearer " + token)
        .body(body)
        .exchange(
            (req, res) -> {
              assertThat(res.getStatusCode().value()).isEqualTo(200);
              return json.readTree(
                  new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8));
            });
  }

  /**
   * BR-115 ①② 채팅 이력 — 답마다 기록·대화 이어 묻기·목록·다시 보기·질문 기록, 질문 원문 없음, 주문 답은 ID 만, 남의 것 404, 지우기, 보존 기간
   * 정리.
   */
  @Test
  void chatHistoryRecordsOwnAnswersWithoutQuestionText() {
    RestClient api =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    String a = TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of());
    // 고객 질문은 기록하지 않는다(2026-12-01 — 고객앱은 대화 이력을 쓰지 않음)
    JsonNode cust = ask(TestJwt.customer("CUS-A"), "주문 취소는 어떻게 하나요?");
    assertThat(cust.path("answerId").isNull()).isTrue();
    assertThat(cust.path("sessionId").isNull()).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM rag_chat_session WHERE owner_subject = 'CUS-A'",
                Integer.class))
        .isZero();
    assertThat(get0(api, "/rag-chat-sessions", TestJwt.customer("CUS-A"))).isEqualTo(403);
    java.util.function.BiFunction<String, String, org.springframework.http.ResponseEntity<String>>
        get =
            (path, token) ->
                api.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .retrieve()
                    .toEntity(String.class);

    JsonNode first = ask(a, "주문 취소는 어떻게 하나요?");
    String sid = first.path("sessionId").asString();
    String firstId = first.path("answerId").asString();
    assertThat(sid).startsWith("chs-");
    assertThat(firstId).startsWith("ans-");
    JsonNode second = askIn(a, "11111111 주문 상태", sid, List.of("주문 취소는 어떻게 하나요?"));
    assertThat(second.path("sessionId").asString()).isEqualTo(sid);
    assertThat(second.path("exit").asString()).isEqualTo("ORDER");

    // 질문 원문은 어디에도 없다
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM rag_answer WHERE citations::text LIKE '%어떻게 하나요%'"
                    + " OR coalesce(answer,'') LIKE '%어떻게 하나요%'",
                Integer.class))
        .isZero();

    JsonNode sessions = json.readTree(get.apply("/rag-chat-sessions", a).getBody()).path("items");
    assertThat(sessions.get(0).path("sessionId").asString()).isEqualTo(sid);
    assertThat(sessions.get(0).path("questionCount").asInt()).isEqualTo(2);

    JsonNode session = json.readTree(get.apply("/rag-chat-sessions/" + sid, a).getBody());
    assertThat(session.path("messages").size()).isEqualTo(2);
    JsonNode orderMsg = session.path("messages").get(1);
    assertThat(orderMsg.path("exit").asString()).isEqualTo("ORDER");
    assertThat(orderMsg.path("orderIds").get(0).asString()).isEqualTo("ORD-A");
    assertThat(orderMsg.toString()).doesNotContain("IN_DELIVERY").doesNotContain("arrival");

    JsonNode replay = json.readTree(get.apply("/rag-answers/" + firstId, a).getBody());
    assertThat(replay.path("citations").size()).isEqualTo(first.path("evidence").size());
    assertThat(replay.path("exit").asString()).isEqualTo(first.path("exit").asString());

    JsonNode hist =
        json.readTree(get.apply("/rag-question-history?size=5", a).getBody()).path("items");
    assertThat(hist.size()).isGreaterThanOrEqualTo(2);
    assertThat(hist.get(0).path("askedAt").asString()).isNotBlank();

    // 남의 것: 다시 보기·대화·이어 묻기 404
    String b = TestJwt.operator("cs-2", List.of("CS_AGENT"), List.of());
    assertThat(get.apply("/rag-answers/" + firstId, b).getStatusCode().value()).isEqualTo(404);
    assertThat(get.apply("/rag-chat-sessions/" + sid, b).getStatusCode().value()).isEqualTo(404);
    Map<String, Object> steal = new java.util.HashMap<>();
    steal.put("question", "주문 취소는 어떻게 하나요?");
    steal.put("sessionId", sid);
    assertThat(
            api.post()
                .uri("/rag-searches")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + b)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("X-Source-System", "it")
                .body(steal)
                .retrieve()
                .toEntity(String.class)
                .getStatusCode()
                .value())
        .isEqualTo(404);

    // 보존 기간: 마지막 질문을 15일 전으로 돌리면 정리 작업이 대화째 지운다
    JsonNode other = ask(a, "주문 취소는 어떻게 하나요?");
    jdbc.update(
        "UPDATE rag_chat_session SET last_asked_at = now() - interval '15 days' WHERE session_id = ?",
        other.path("sessionId").asString());
    chatHistory.purge();
    assertThat(
            get.apply("/rag-answers/" + other.path("answerId").asString(), a)
                .getStatusCode()
                .value())
        .isEqualTo(404);
    assertThat(get.apply("/rag-chat-sessions/" + sid, a).getStatusCode().value()).isEqualTo(200);

    // 지우기
    assertThat(
            api.delete()
                .uri("/rag-chat-sessions/" + sid)
                .header("Authorization", "Bearer " + a)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("X-Source-System", "it")
                .retrieve()
                .toEntity(String.class)
                .getStatusCode()
                .value())
        .isEqualTo(204);
    assertThat(get.apply("/rag-answers/" + firstId, a).getStatusCode().value()).isEqualTo(404);
  }

  JsonNode askAbout(String token, String q, String orderId) {
    Map<String, Object> body = new java.util.HashMap<>();
    body.put("question", q);
    body.put("orderId", orderId);
    return RestClient.create()
        .post()
        .uri("http://localhost:" + port + "/api/v1/rag-searches")
        .contentType(MediaType.APPLICATION_JSON)
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("X-Source-System", "it")
        .header("Authorization", "Bearer " + token)
        .body(body)
        .exchange(
            (req, res) -> {
              assertThat(res.getStatusCode().value()).isEqualTo(200);
              return json.readTree(
                  new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8));
            });
  }

  /** 주문 건 문의(2026-12-01) — 고른 주문 하나로: 주문 질문은 ORDER, 정책 질문은 문서 + 그 주문, 남의·숨긴 주문은 오류 없이 NO_MATCH. */
  @Test
  void pickedOrderAnswersAboutThatOrderOnly() {
    String a = TestJwt.customer("CUS-A");
    JsonNode when = askAbout(a, "언제 와요?", "ORD-A2");
    assertThat(when.path("exit").asString()).isEqualTo("ORDER");
    assertThat(when.path("orders").path("status").asString()).isEqualTo("READY");
    assertThat(when.path("orders").path("items").size()).isEqualTo(1);
    assertThat(when.path("orders").path("items").get(0).path("orderId").asString())
        .isEqualTo("ORD-A2");

    JsonNode policy = askAbout(a, "주문 취소는 어떻게 하나요?", "ORD-A");
    assertThat(policy.path("exit").asString()).isNotEqualTo("ORDER");
    assertThat(policy.path("orders").path("status").asString()).isEqualTo("READY");
    assertThat(policy.path("orders").path("items").get(0).path("orderId").asString())
        .isEqualTo("ORD-A");
    // 주문+정책 사실 묶음(지시서 1011 §8.3): 취소 질문 — 가능 여부 단정 없이 안내, 확인 질문 없음
    assertThat(policy.path("orderPolicy").path("claimType").asString()).isEqualTo("CANCEL");
    assertThat(policy.path("orderPolicy").path("facts").path("statusLabel").asString())
        .isEqualTo("배송 중");
    assertThat(policy.path("orderPolicy").path("questions").size()).isZero();
    // 받은 주문의 반품 질문 — 사실·확인 질문, "가능/불가" 결론 없음
    JsonNode ret = askAbout(a, "이거 반품 할 수 있나요?", "ORD-A2");
    JsonNode op = ret.path("orderPolicy");
    assertThat(op.path("claimType").asString()).isEqualTo("RETURN");
    assertThat(op.path("facts").path("orderId").asString()).isEqualTo("ORD-A2");
    assertThat(op.path("facts").path("status").asString()).isEqualTo("COMPLETED");
    assertThat(op.path("questions"))
        .extracting(JsonNode::asString)
        .containsExactly("상품을 개봉하거나 사용하셨나요?", "상품에 파손·오배송·품질 문제가 있나요?");
    assertThat(op.path("factsAsOf").asString()).isEqualTo("2026-11-30T09:30:00Z");
    assertThat(op.path("note").asString()).contains("신청할 때 확정");
    assertThat(ret.toString()).doesNotContain("반품 가능합니다", "반품할 수 없");
    // 주문 질문·남의 주문에는 없다
    assertThat(when.path("orderPolicy").isNull() || when.path("orderPolicy").isMissingNode())
        .isTrue();

    for (String notMine : List.of("ORD-B", "ORD-AH", "ORD-NOPE")) {
      JsonNode r = askAbout(a, "언제 와요?", notMine);
      assertThat(r.path("exit").asString()).as(notMine).isNotEqualTo("ORDER");
      assertThat(r.path("orders").path("status").asString()).as(notMine).isEqualTo("NO_MATCH");
      assertThat(r.path("orders").path("items").size()).as(notMine).isZero();
      assertThat(r.path("orderPolicy").isNull() || r.path("orderPolicy").isMissingNode())
          .as(notMine)
          .isTrue();
    }
  }

  static int get0(RestClient api, String path, String token) {
    return api.get()
        .uri(path)
        .header("Authorization", "Bearer " + token)
        .retrieve()
        .toEntity(String.class)
        .getStatusCode()
        .value();
  }

  static void op(RestClient es, String docId, String heading, String content) {
    Map<String, Object> d = new java.util.LinkedHashMap<>();
    d.put("chunkId", "op-" + Integer.toHexString((docId + heading).hashCode()));
    d.put("documentId", docId);
    d.put("accessScope", "OPERATOR");
    d.put("documentType", "POLICY");
    d.put("title", docId);
    d.put("heading", heading);
    d.put("sectionPath", docId + " > " + heading);
    d.put("ordinal", 0);
    d.put("content", content);
    d.put("status", "ACTIVE");
    es.put()
        .uri("/rag-operator/_doc/{id}", d.get("chunkId"))
        .contentType(MediaType.APPLICATION_JSON)
        .body(d)
        .retrieve()
        .toBodilessEntity();
  }

  /** BR-115 ⑤ 상담 도우미 — 본인 확인 절 + 종류·상태별 근거(본문 포함, 겹침 없음), 상담원만, 잘못된 종류 400. */
  @Test
  void consultGuideShowsIdentityAndPolicies() {
    RestClient api =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    java.util.function.BiFunction<String, String, org.springframework.http.ResponseEntity<String>>
        get =
            (path, token) ->
                api.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .header("X-Source-System", "it")
                    .retrieve()
                    .toEntity(String.class);
    String cs = TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of());
    var r =
        get.apply(
            "/rag-consult-guides?category=ORDER&memberFound=true&orderStatus=IN_DELIVERY", cs);
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    JsonNode g = json.readTree(r.getBody());
    assertThat(g.path("category").asString()).isEqualTo("ORDER");
    assertThat(g.path("memberFound").asBoolean()).isTrue();
    assertThat(g.path("orderStatus").asString()).isEqualTo("IN_DELIVERY");
    assertThat(g.path("identity").path("heading").asString()).isEqualTo("제15조 본인 확인");
    assertThat(g.path("identity").path("excerpt").asString()).contains("본인 확인");
    List<String> headings = new java.util.ArrayList<>();
    for (JsonNode p : g.path("policies")) {
      headings.add(p.path("heading").asString());
      assertThat(p.path("excerpt").asString()).isNotBlank();
    }
    assertThat(headings).contains("제3조 고객센터 대리 취소", "제2조 배송 중 지연").doesNotContain("제15조 본인 확인");
    assertThat(headings).doesNotHaveDuplicates();
    assertThat(get.apply("/rag-consult-guides?category=NOPE", cs).getStatusCode().value())
        .isEqualTo(400);
    assertThat(
            get.apply(
                    "/rag-consult-guides?category=ORDER",
                    TestJwt.operator("md-1", List.of("MD"), List.of()))
                .getStatusCode()
                .value())
        .isEqualTo(403);
    assertThat(
            get.apply("/rag-consult-guides?category=ORDER", TestJwt.customer("CUS-A"))
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }

  JsonNode listOrders(String token, String query, int expectStatus) {
    return RestClient.create()
        .get()
        .uri("http://localhost:" + port + "/api/v1/orders" + query)
        .header("Authorization", "Bearer " + token)
        .exchange(
            (req, res) -> {
              String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
              assertThat(res.getStatusCode().value()).as(body).isEqualTo(expectStatus);
              return body.isEmpty() ? json.createObjectNode() : json.readTree(body);
            });
  }

  /**
   * 고객 전체 주문 목록(지시서 1011 §7) — order-service listOrders 와 같은 계약을 검색 사본으로: 본인·숨기지 않은 주문만, 확정 순, 쪽 넘김
   * 커서는 고객· 조건에 묶임, 상태·상품명 부분 일치, 직원 403, 잘못된 기간 400.
   */
  @Test
  void customerFullOrderListFromCopy() {
    String a = TestJwt.customer("CUS-A");
    JsonNode all = listOrders(a, "", 200);
    assertThat(all.path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A", "ORD-A2"); // 숨긴 주문·남의 주문 없음, 최근 확정 순
    JsonNode first = all.path("items").get(0);
    assertThat(first.path("orderNumber").asString()).isEqualTo("11111111");
    assertThat(first.path("itemCount").asInt()).isEqualTo(1);
    assertThat(first.path("totalAmount").asInt()).isEqualTo(9900);
    assertThat(first.path("representativeItem").path("productName").asString()).isEqualTo("매운 라면");
    assertThat(first.path("lines").get(0).path("lineAmount").asInt()).isEqualTo(9900);
    assertThat(
            first.path("lines").get(0).has("freeQuantity")
                && !first.path("lines").get(0).path("freeQuantity").isNull())
        .as("무료 수량을 모르면 지어내지 않는다")
        .isFalse();
    assertThat(all.path("asOf").asString()).isEqualTo("2026-11-30T09:30:00Z");
    assertThat(all.toString()).doesNotContain("customerId", "CUS-B", "우유");

    // 쪽 넘김: 1건씩 — 중복·누락 없이
    JsonNode p1 = listOrders(a, "?size=1", 200);
    assertThat(p1.path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A");
    String next = p1.path("page").path("nextCursor").asString();
    JsonNode p2 = listOrders(a, "?size=1&cursor=" + next, 200);
    assertThat(p2.path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A2");
    assertThat(p2.path("page").path("nextCursor").isNull()).isTrue();
    // 남의 커서·조건이 다른 커서는 400
    listOrders(TestJwt.customer("CUS-B"), "?size=1&cursor=" + next, 400);
    listOrders(a, "?size=1&status=COMPLETED&cursor=" + next, 400);

    // 상태·상품명 부분 일치(대소문자·앞뒤 공백 무시)
    assertThat(listOrders(a, "?status=COMPLETED", 200).path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A2");
    assertThat(listOrders(a, "?q= 라면 ", 200).path("items")) // 앞뒤 공백 — RestClient 가 한 번 인코딩
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A");
    // 0.20.0 문장 이해(2026-12-02 사용자 "문장 이해 검색"): 상태 낱말 → 상태 조건, 군말은 빼고 상품 낱말만
    JsonNode doneText = listOrders(a, "?q=배송 완료된 주문", 200);
    assertThat(doneText.path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A2");
    assertThat(doneText.path("queryLabel").asString()).isEqualTo("배송 완료");
    JsonNode ramenText = listOrders(a, "?q=라면 주문 내역", 200);
    assertThat(ramenText.path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A");
    assertThat(ramenText.path("queryLabel").asString()).isEqualTo("라면");
    assertThat(listOrders(a, "?q=배송 완료된 라면", 200).path("items")).isEmpty();
    assertThat(listOrders(a, "", 200).path("queryLabel").isNull()).isTrue();
    // 기간(둘 다 포함): 11-29 하루 — ORD-A2(11-29 18시 서울) 만
    assertThat(listOrders(a, "?from=2026-11-29&to=2026-11-29", 200).path("items"))
        .extracting(n -> n.path("orderId").asString())
        .containsExactly("ORD-A2");
    listOrders(a, "?from=2026-11-30&to=2026-11-29", 400);
    listOrders(a, "?status=UNKNOWN_STATUS", 400);

    // 주문 없음 — 빈 목록(200), 직원은 403
    assertThat(listOrders(TestJwt.customer("CUS-NONE"), "", 200).path("items").size()).isZero();
    listOrders(TestJwt.operator("cs-1", List.of("CS_AGENT"), List.of()), "", 403);
  }

  /**
   * 클레임 진행(2026-12-01 지시서 1011 클레임 연결 — 사용자 "추천대로"): 고객은 자기 것·VISIBLE 만(주문과 안 이어진 것·남의 것 없음), 0건은
   * 정상 빈 목록. 고른 주문 + 정책 질문에는 그 주문의 클레임을 붙인다(가능 여부는 단정하지 않음).
   */
  @Test
  void customerClaimProgressFromCopy() {
    String a = TestJwt.customer("CUS-A");
    JsonNode r = ask(a, "반품 신청한 거 어떻게 됐어요?");
    assertThat(r.path("exit").asString()).isEqualTo("ORDER");
    assertThat(r.path("claims").path("status").asString()).isEqualTo("READY");
    assertThat(r.path("claims").path("items"))
        .extracting(n -> n.path("claimId").asString())
        .containsExactly("CLM-A2"); // PENDING_LINK·남의 것 없음
    JsonNode c = r.path("claims").path("items").get(0);
    assertThat(c.path("typeLabel").asString()).isEqualTo("반품");
    assertThat(c.path("stateLabel").asString()).isEqualTo("진행 중");
    assertThat(c.path("refundLabel").asString()).isEqualTo("환불 진행 중");
    assertThat(r.path("answer").asString()).isEqualTo("주문번호 11112222 반품 1(두부): 진행 중, 환불 진행 중.");
    assertThat(r.toString()).doesNotContain("CUS-B", "CLM-AX", "customerId");

    // 클레임 없는 고객 — 빈 목록(문서 검색으로 넘기지 않음)
    JsonNode none = ask(TestJwt.customer("CUS-NONE"), "환불 언제 돼요?");
    assertThat(none.path("claims").path("items").size()).isZero();
    assertThat(none.path("answer").asString()).isEqualTo("접수된 취소·반품·교환이 없어요.");

    // 방법 질문은 클레임 진행이 아니다(문서)
    JsonNode how = ask(a, "반품은 어떻게 하나요?");
    assertThat(how.path("claims").isNull() || how.path("claims").isMissingNode()).isTrue();

    // 고른 주문 + 정책 질문 — 그 주문의 클레임을 붙인다
    JsonNode picked = askAbout(a, "이거 반품 할 수 있나요?", "ORD-A2");
    assertThat(picked.path("orderPolicy").path("claims"))
        .extracting(n -> n.path("claimId").asString())
        .containsExactly("CLM-A2");

    // 상담원: 주문번호가 있으면 그 주문의 클레임(남의 고객 것도), 없으면 클레임 목록 없이 문서로
    String cs = TestJwt.operator("cs-claim", List.of("CS_AGENT"), List.of());
    JsonNode byNumber = ask(cs, "22222222 환불 진행 상황 알려줘");
    assertThat(byNumber.path("claims").path("items"))
        .extracting(n -> n.path("claimId").asString())
        .containsExactly("CLM-B");
    JsonNode noNumber = ask(cs, "환불 진행 상황 알려줘");
    assertThat(noNumber.path("claims").isNull() || noNumber.path("claims").isMissingNode())
        .isTrue();
    // 고객이 남의 주문번호로 물어도 자기 것만(0건)
    assertThat(ask(a, "22222222 환불 언제 돼요?").path("claims").path("items").size()).isZero();
  }
}
