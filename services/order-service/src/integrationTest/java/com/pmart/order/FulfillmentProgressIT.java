package com.pmart.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.EventEnvelopeFixtures;
import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * O-1(2026-11-16): MFC 포장 인계(PackageHandedOver) → 인계 수량·IN_DELIVERY, 배송 전달 완료(DeliveryCompleted) →
 * 전달 수량·COMPLETED·OrderCompleted. 같은 업무 키 재발행은 한 번, 역순(전달 먼저)도 받는다, 수량이 맞지 않으면 반영하지 않고 MISMATCH.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.security.service-token.client-secret=progress-test",
      "pmart.messaging.outbox.delete-after-insert=false"
    })
@Import(TestJwtConfiguration.class)
class FulfillmentProgressIT extends PostgresKafkaContainerSupport {

  @Autowired JdbcTemplate jdbc;
  @Autowired KafkaTemplate<String, String> kafka;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  /**
   * 오배송 재발송(2026-11-16, ADR-0052 결정 4·5): 다 전달된 주문에 RESHIPMENT → 미이행·재발송 +q(상태 그대로), 재고 없는 품목은 이어서
   * SHORTAGE(취소 — 환불 근거), 재발송 상품의 인계·전달은 대사 불일치 없이 반영되고 보낼 수량을 넘으면 MISMATCH.
   */
  @Test
  void reshipmentReopensDeliverableAndShortageCancelsOnlyMissingLine() throws Exception {
    String orderId = order("PREPARING", 3, 2);
    String deliveryId = "DLV-" + UUID.randomUUID();
    handover(
        orderId,
        "HO-" + UUID.randomUUID(),
        deliveryId,
        List.of(line(orderId + "-L1", 3), line(orderId + "-L2", 2)));
    delivered(orderId, deliveryId, List.of(line(orderId + "-L1", 3), line(orderId + "-L2", 2)));
    await(() -> "COMPLETED".equals(status(orderId)));

    String caseId = "CASE-" + UUID.randomUUID();
    var r =
        change(
            orderId,
            "rs-" + caseId,
            Map.of(
                "reason",
                "RESHIPMENT",
                "sourceRef",
                caseId,
                "changes",
                List.of(line2(orderId + "-L1", 3), line2(orderId + "-L2", 2))));
    assertThat(r.getStatusCode().value()).isEqualTo(200);
    assertThat(qty(orderId + "-L1", "unfulfilled_qty")).isEqualTo(3);
    assertThat(qty(orderId + "-L1", "reshipped_qty")).isEqualTo(3);
    assertThat(status(orderId)).isEqualTo("COMPLETED"); // 뒤로 가지 않음
    // 같은 키 재생, 한도 넘음 409
    assertThat(
            change(
                    orderId,
                    "rs-" + caseId,
                    Map.of(
                        "reason",
                        "RESHIPMENT",
                        "sourceRef",
                        caseId,
                        "changes",
                        List.of(line2(orderId + "-L1", 3), line2(orderId + "-L2", 2))))
                .getStatusCode()
                .value())
        .isEqualTo(200);
    assertThat(qty(orderId + "-L1", "reshipped_qty")).isEqualTo(3);
    assertThat(
            change(
                    orderId,
                    "rs2-" + caseId,
                    Map.of("reason", "RESHIPMENT", "changes", List.of(line2(orderId + "-L1", 1))))
                .getStatusCode()
                .value())
        .isEqualTo(409);
    // L2 재고 없음 → SHORTAGE(재발송 안 함 — 환불 근거)
    assertThat(
            change(
                    orderId,
                    "sh-" + caseId,
                    Map.of(
                        "reason",
                        "SHORTAGE",
                        "sourceRef",
                        caseId,
                        "changes",
                        List.of(line2(orderId + "-L2", 2))))
                .getStatusCode()
                .value())
        .isEqualTo(200);
    assertThat(qty(orderId + "-L2", "cancelled_before_ship_qty")).isEqualTo(2);
    assertThat(status(orderId)).isEqualTo("COMPLETED");

    // 재발송 상품 인계·전달 — 대사 불일치 없이
    String reDelivery = "DLV-" + UUID.randomUUID();
    handover(orderId, "HO-" + UUID.randomUUID(), reDelivery, List.of(line(orderId + "-L1", 3)));
    delivered(orderId, reDelivery, List.of(line(orderId + "-L1", 3)));
    await(() -> qty(orderId + "-L1", "delivered_qty") == 6);
    assertThat(qty(orderId + "-L1", "unfulfilled_qty")).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM order_fulfillment_fact WHERE order_id = ? AND state ="
                    + " 'MISMATCH'",
                Integer.class,
                orderId))
        .isZero();
    assertThat(status(orderId)).isEqualTo("COMPLETED");

    // 오배송 다시 배송(ADR-0065) 완료는 수량에 다시 세지 않는다 — MISMATCH 도 남기지 않는다
    String redelivery = "DLV-" + UUID.randomUUID();
    deliveredWithPurpose(
        orderId, redelivery, List.of(line(orderId + "-L1", 3)), "MISDELIVERY_REDELIVERY");
    Thread.sleep(2000);
    assertThat(qty(orderId + "-L1", "delivered_qty")).isEqualTo(6);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM order_fulfillment_fact WHERE source_ref = ?",
                Integer.class,
                redelivery))
        .isZero();
  }

  private void deliveredWithPurpose(
      String orderId, String deliveryId, List<Map<String, Object>> lines, String purpose)
      throws Exception {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("deliveryId", deliveryId);
    p.put("orderId", orderId);
    p.put("riderId", "RD-1");
    p.put("lines", lines);
    p.put("method", "CONTACTLESS");
    p.put("purpose", purpose);
    p.put("deliveredAt", Instant.now().toString());
    kafka
        .send(
            "delivery.delivery.v1",
            deliveryId,
            com.pmart.common.test.EventEnvelopeFixtures.envelope("DeliveryCompleted")
                .from("delivery-execution-service")
                .aggregate("Delivery", deliveryId, 5)
                .payload(p)
                .buildJson())
        .get();
  }

  private org.springframework.http.ResponseEntity<String> change(
      String orderId, String key, Map<String, Object> body) {
    return org.springframework.web.client.RestClient.builder()
        .baseUrl("http://localhost:" + port + "/api/v1")
        .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, s) -> {})
        .build()
        .post()
        .uri("/internal/orders/{id}/line-quantity-changes", orderId)
        .headers(
            h -> {
              h.setBearerAuth(com.pmart.common.test.TestJwt.service("order-orchestration-service"));
              h.set("Idempotency-Key", key);
              h.set("X-Source-System", "order-orchestration-service");
            })
        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(String.class);
  }

  private static Map<String, Object> line2(String orderLineId, int qty) {
    return Map.of("orderLineId", orderLineId, "qty", qty);
  }

  /** BR-61(0.15.0, 2026-11-19): 배송 생성 → 고객 주문 조회 shipments(deliveryId), 회수는 빼고, 상태는 앞으로만. */
  @Test
  void customerOrderShowsDeliveryAfterDispatch() throws Exception {
    String orderId = order("PREPARING", 3, 2);
    // 이 시험 도우미의 품절 선택(CANCEL_ITEM)·배달팁 사유(BASE)는 계약 밖 — 고객 조회 응답을 만들 수 있게 계약 값으로
    jdbc.update(
        "UPDATE customer_order SET out_of_stock_preference = 'CANCEL_OOS_ONLY',"
            + " delivery_tip_reason = 'STANDARD' WHERE order_id = ?",
        orderId);
    String token = com.pmart.common.test.TestJwt.customer("ACC-PG");
    var http =
        org.springframework.web.client.RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(org.springframework.http.HttpStatusCode::isError, (q, r) -> {})
            .build();
    java.util.function.Supplier<tools.jackson.databind.JsonNode> view =
        () ->
            new tools.jackson.databind.ObjectMapper()
                .readTree(
                    http.get()
                        .uri("/orders/" + orderId)
                        .headers(h -> h.setBearerAuth(token))
                        .retrieve()
                        .body(String.class));
    tools.jackson.databind.JsonNode before = view.get();
    assertThat(before.path("orderId").asString()).as(before.toString()).isEqualTo(orderId);
    assertThat(before.path("shipments").isArray() && before.path("shipments").isEmpty())
        .as("배송 전에는 빈 배열")
        .isTrue();

    String deliveryId = "DLV-" + UUID.randomUUID();
    deliveryEvent(
        "DeliveryCreated",
        deliveryId,
        Map.of(
            "deliveryId",
            deliveryId,
            "orderId",
            orderId,
            "shipmentId",
            orderId + "-S1",
            "type",
            "FORWARD",
            "mfcId",
            "MFC-PG",
            "dropAddressRef",
            "order:" + orderId),
        1);
    String returnId = "DLV-RT-" + UUID.randomUUID();
    deliveryEvent(
        "DeliveryCreated",
        returnId,
        Map.of(
            "deliveryId",
            returnId,
            "orderId",
            orderId,
            "shipmentId",
            orderId + "-R1",
            "type",
            "RETURN",
            "mfcId",
            "MFC-PG",
            "dropAddressRef",
            "mfc:MFC-PG"),
        1);
    await(() -> view.get().path("shipments").size() == 1);
    tools.jackson.databind.JsonNode sh = view.get().path("shipments").get(0);
    assertThat(sh.path("deliveryId").asString()).isEqualTo(deliveryId);
    assertThat(sh.path("shipmentId").asString()).isEqualTo(orderId + "-S1");
    assertThat(sh.path("state").asString()).isEqualTo("READY");
    assertThat(sh.path("lines")).hasSize(2);

    deliveryEvent(
        "PickupCompleted",
        deliveryId,
        Map.of(
            "deliveryId",
            deliveryId,
            "orderId",
            orderId,
            "packageIds",
            List.of("PKG-1"),
            "handoverIds",
            List.of("HO-1"),
            "pickedUpAt",
            Instant.now().toString()),
        3);
    await(() -> "IN_DELIVERY".equals(view.get().path("shipments").get(0).path("state").asString()));
    // 늦게 온 배정 사건은 되돌리지 않는다
    deliveryEvent(
        "DeliveryAssigned",
        deliveryId,
        Map.of(
            "deliveryId",
            deliveryId,
            "orderId",
            orderId,
            "riderId",
            "RD-PG",
            "assignmentVersion",
            1,
            "acceptedAt",
            Instant.now().toString()),
        2);
    Thread.sleep(1500);
    assertThat(view.get().path("shipments").get(0).path("state").asString())
        .isEqualTo("IN_DELIVERY");
    assertThat(view.get().path("shipments")).as("회수 배송은 고객 주문에 없다").hasSize(1);

    // O-10(2026-11-19): 실패 확정 → 되돌리기면 다시 진행 중(순위를 뒤로 돌리는 유일한 사건)
    deliveryEvent(
        "DeliveryFailed",
        deliveryId,
        Map.of(
            "deliveryId",
            deliveryId,
            "orderId",
            orderId,
            "reason",
            "RIDER_INCIDENT",
            "failedAt",
            Instant.now().toString()),
        4);
    await(() -> "FAILED".equals(view.get().path("shipments").get(0).path("state").asString()));
    deliveryEvent(
        "DeliveryFailureReverted",
        deliveryId,
        Map.of(
            "deliveryId",
            deliveryId,
            "orderId",
            orderId,
            "deliveryType",
            "FORWARD",
            "originalReason",
            "RIDER_INCIDENT",
            "restoredState",
            "PICKED_UP",
            "revertedAt",
            Instant.now().toString()),
        5);
    await(() -> "IN_DELIVERY".equals(view.get().path("shipments").get(0).path("state").asString()));
  }

  private void deliveryEvent(
      String type, String deliveryId, Map<String, Object> payload, int version) {
    String json =
        EventEnvelopeFixtures.envelope(type)
            .from(
                type.equals("PickupCompleted")
                    ? "delivery-execution-service"
                    : "delivery-dispatch-service")
            .aggregate("Delivery", deliveryId, version)
            .payload(payload)
            .buildJson();
    kafka.send("delivery.delivery.v1", deliveryId, json).join();
  }

  @Test
  void handoverThenDeliveryCompletesOrderOnce() throws Exception {
    String orderId = order("PREPARING", 3, 2);
    String handoverId = "HO-" + UUID.randomUUID();
    String deliveryId = "DLV-" + UUID.randomUUID();

    // 인계: L1 은 LOT 두 개로 나눠 옴. 같은 handoverId 를 사건 ID 만 바꿔 다시 보내도 한 번
    for (int i = 0; i < 2; i++) {
      handover(
          orderId,
          handoverId,
          deliveryId,
          List.of(line(orderId + "-L1", 2), line(orderId + "-L1", 1), line(orderId + "-L2", 2)));
    }
    await(() -> "IN_DELIVERY".equals(status(orderId)));
    Thread.sleep(1500);
    assertThat(qty(orderId + "-L1", "handed_over_qty")).isEqualTo(3);
    assertThat(qty(orderId + "-L1", "unfulfilled_qty")).isZero();
    assertThat(qty(orderId + "-L2", "handed_over_qty")).isEqualTo(2);
    assertThat(outbox(orderId, "OrderLineQuantityChanged")).isEqualTo(2);
    // O-15: 따로 사건이 없던 IN_DELIVERY 도 상태 변경으로 알린다(같은 인계 두 번이어도 한 번)
    assertThat(statusChanges(orderId)).containsExactly("PREPARING>IN_DELIVERY@2");

    // 전달 완료(두 번 와도 한 번) → COMPLETED, OrderCompleted 한 건
    for (int i = 0; i < 2; i++) {
      delivered(orderId, deliveryId, List.of(line(orderId + "-L1", 3), line(orderId + "-L2", 2)));
    }
    await(() -> "COMPLETED".equals(status(orderId)));
    Thread.sleep(1500);
    assertThat(qty(orderId + "-L1", "delivered_qty")).isEqualTo(3);
    assertThat(qty(orderId + "-L2", "delivered_qty")).isEqualTo(2);
    assertThat(outbox(orderId, "OrderCompleted")).isEqualTo(1);
    assertThat(outbox(orderId, "OrderPartiallyDelivered")).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE type = 'OrderCompleted' AND aggregateid = ?",
                String.class,
                orderId))
        .contains(deliveryId);
    assertThat(version(orderId)).isEqualTo(3); // 1 → 인계 2 → 전달 3
    assertThat(statusChanges(orderId))
        .containsExactly("PREPARING>IN_DELIVERY@2", "IN_DELIVERY>COMPLETED@3");
  }

  /** OrderStatusChanged 를 "이전>새@버전" 으로, 버전 순. */
  private List<String> statusChanges(String orderId) {
    return jdbc.queryForList(
        "SELECT (payload::json -> 'payload' ->> 'previousStatus') || '>' || (payload::json -> 'payload'"
            + " ->> 'status') || '@' || (payload::json -> 'payload' ->> 'orderVersion') FROM outbox_event"
            + " WHERE type = 'OrderStatusChanged' AND aggregateid = ? ORDER BY (payload::json ->"
            + " 'payload' ->> 'orderVersion')::int",
        String.class,
        orderId);
  }

  @Test
  void deliveryBeforeHandoverIsKeptAndMismatchIsRecorded() throws Exception {
    String orderId = order("PREPARING", 2, 1);
    String deliveryId = "DLV-" + UUID.randomUUID();

    // 일부만 전달 → PARTIALLY_DELIVERED + OrderPartiallyDelivered
    delivered(orderId, deliveryId, List.of(line(orderId + "-L1", 2)));
    await(() -> "PARTIALLY_DELIVERED".equals(status(orderId)));
    assertThat(outbox(orderId, "OrderPartiallyDelivered")).isEqualTo(1);

    // 뒤늦은 인계는 수량만 반영, 상태는 되돌리지 않는다
    handover(orderId, "HO-" + UUID.randomUUID(), deliveryId, List.of(line(orderId + "-L1", 2)));
    await(() -> qty(orderId + "-L1", "handed_over_qty") == 2);
    assertThat(status(orderId)).isEqualTo("PARTIALLY_DELIVERED");

    // 미이행보다 많은 인계 → 반영 안 함, MISMATCH 로 남김
    String bad = "HO-" + UUID.randomUUID();
    handover(orderId, bad, deliveryId, List.of(line(orderId + "-L2", 5)));
    await(
        () ->
            "MISMATCH"
                .equals(
                    jdbc
                        .queryForList(
                            "SELECT state FROM order_fulfillment_fact WHERE kind = 'HANDOVER' AND source_ref = ?",
                            String.class,
                            bad)
                        .stream()
                        .findFirst()
                        .orElse(null)));
    assertThat(qty(orderId + "-L2", "handed_over_qty")).isZero();
    assertThat(qty(orderId + "-L2", "unfulfilled_qty")).isEqualTo(1);
  }

  /**
   * O-7(2026-11-17, claim CL-1 추가 결정 9): claim 반품 종결(ClaimClosed
   * RETURN_REFUNDED·RETURN_SHORT_CLOSED)의 returnedLines → 행 반품 수량 +q(클레임 하나에 한 번), 상태 그대로·버전
   * +1·OrderLineQuantityChanged(reason RETURN). 취소된 반품은 수량 없음, 한도(전달 − 이미 반품)를 넘으면 반영 없이 MISMATCH.
   */
  @Test
  void returnClosedClaimsRecordReturnedQty() throws Exception {
    String orderId = order("PREPARING", 3, 2);
    String deliveryId = "DLV-" + UUID.randomUUID();
    handover(
        orderId,
        "HO-" + UUID.randomUUID(),
        deliveryId,
        List.of(line(orderId + "-L1", 3), line(orderId + "-L2", 2)));
    delivered(orderId, deliveryId, List.of(line(orderId + "-L1", 3), line(orderId + "-L2", 2)));
    await(() -> "COMPLETED".equals(status(orderId)));
    int v0 = version(orderId);
    int changed0 = outbox(orderId, "OrderLineQuantityChanged");

    String claimId = "CLM-" + UUID.randomUUID();
    claimClosed(
        orderId,
        claimId,
        "RETURN_REFUNDED",
        List.of(returned(orderId + "-L1", 2), returned(orderId + "-L2", 1)));
    await(() -> qty(orderId + "-L1", "returned_qty") == 2);
    assertThat(qty(orderId + "-L2", "returned_qty")).isEqualTo(1);
    assertThat(status(orderId)).isEqualTo("COMPLETED");
    assertThat(version(orderId)).isEqualTo(v0 + 1);
    assertThat(outbox(orderId, "OrderLineQuantityChanged")).isEqualTo(changed0 + 2);
    String reason =
        jdbc.queryForObject(
            "SELECT payload::json -> 'payload' ->> 'reason' FROM outbox_event WHERE type ="
                + " 'OrderLineQuantityChanged' AND aggregateid = ? ORDER BY created_at DESC LIMIT 1",
            String.class,
            orderId);
    assertThat(reason).isEqualTo("RETURN");
    // 내부 조회(claim·review 가 보는 값)
    var res =
        org.springframework.web.client.RestClient.create()
            .get()
            .uri("http://localhost:" + port + "/api/v1/internal/orders/" + orderId)
            .header("X-Source-System", "review-service")
            .retrieve()
            .body(String.class);
    var n = new tools.jackson.databind.ObjectMapper().readTree(res);
    assertThat(n.path("lines").get(0).path("returnedQty").asInt()).isEqualTo(2);

    // 같은 클레임이 다시 와도(사건 ID 다름) 한 번, 취소된 반품은 수량 없음
    claimClosed(orderId, claimId, "RETURN_REFUNDED", List.of(returned(orderId + "-L1", 2)));
    claimClosed(
        orderId,
        "CLM-" + UUID.randomUUID(),
        "RETURN_CANCELLED",
        List.of(returned(orderId + "-L1", 1)));
    // 한도(전달 3 − 반품 2 = 1)를 넘음 → MISMATCH, 반영 없음
    String over = "CLM-" + UUID.randomUUID();
    claimClosed(orderId, over, "RETURN_REFUNDED", List.of(returned(orderId + "-L1", 2)));
    await(
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM order_fulfillment_fact WHERE kind = 'RETURN' AND source_ref = ?"
                        + " AND state = 'MISMATCH'",
                    Integer.class,
                    over)
                == 1);
    assertThat(qty(orderId + "-L1", "returned_qty")).isEqualTo(2);
    // 받은 만큼만 끝낸 반품도 반품 수량
    claimClosed(
        orderId,
        "CLM-" + UUID.randomUUID(),
        "RETURN_SHORT_CLOSED",
        List.of(returned(orderId + "-L1", 1)));
    await(() -> qty(orderId + "-L1", "returned_qty") == 3);
    assertThat(qty(orderId + "-L2", "returned_qty")).isEqualTo(1);
    assertThat(version(orderId)).isEqualTo(v0 + 2);
  }

  // ---------- helpers ----------

  private static Map<String, Object> returned(String orderLineId, int qty) {
    Map<String, Object> l = new LinkedHashMap<>();
    l.put("orderLineId", orderLineId);
    l.put("qty", qty);
    return l;
  }

  private void claimClosed(
      String orderId, String claimId, String outcome, List<Map<String, Object>> lines) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("claimId", claimId);
    p.put("orderId", orderId);
    p.put("outcome", outcome);
    p.put("type", "RETURN");
    p.put("returnedLines", lines); // 취소 종결(RETURN_CANCELLED 등)에 행이 와도 반영하지 않는다
    p.put("closedAt", Instant.now().toString());
    String json =
        EventEnvelopeFixtures.envelope("ClaimClosed")
            .from("claim-service")
            .aggregate("Claim", claimId, 5)
            .payload(p)
            .buildJson();
    kafka.send("order.claim.v1", claimId, json).join();
  }

  /** 라이더 앱 요청 §1(2026-11-16): 라이더용 주문 요약 — 보낼 수량·단가×수량·합계·요청사항, 이름 없으면 sku. */
  @Test
  void riderSummaryShowsItemsAmountsAndNote() throws Exception {
    String orderId = order("CONFIRMED", 3, 2);
    jdbc.update("UPDATE customer_order SET delivery_note = '문 앞에 두세요' WHERE order_id = ?", orderId);
    jdbc.update(
        "UPDATE customer_order_line SET product_name = '사과 1kg', cancelled_before_ship_qty = 1,"
            + " unfulfilled_qty = 2 WHERE order_line_id = ?",
        orderId + "-L1");
    var res =
        org.springframework.web.client.RestClient.create()
            .get()
            .uri(
                "http://localhost:"
                    + port
                    + "/api/v1/internal/orders/"
                    + orderId
                    + "/rider-summary")
            .header("X-Source-System", "delivery-dispatch-service")
            .retrieve()
            .body(String.class);
    var n = new tools.jackson.databind.ObjectMapper().readTree(res);
    assertThat(n.path("items").get(0).path("name").asString()).isEqualTo("사과 1kg");
    assertThat(n.path("items").get(0).path("orderLineId").asString())
        .isNotBlank(); // 회수 줄과 짝(2026-11-17)
    assertThat(n.path("items").get(0).path("qty").asInt()).isEqualTo(2);
    assertThat(n.path("items").get(0).path("lineAmount").asInt()).isEqualTo(2000);
    assertThat(n.path("items").get(1).path("name").asString()).isEqualTo("E-00000002");
    assertThat(n.path("itemAmount").asInt()).isEqualTo(4000);
    assertThat(n.path("deliveryNote").asString()).isEqualTo("문 앞에 두세요");
    assertThat(res).doesNotContain("receiver").doesNotContain("phone");
  }

  private String order(String status, int q1, int q2) {
    String orderId = "ORD-PG-" + UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO customer_order (order_id, account_id, draft_id, mfc_id, status, version,"
            + " delivery_mode, out_of_stock_preference, shopping_address_id, quote_version,"
            + " price_version, item_amount, delivery_tip_base, delivery_tip, delivery_tip_reason,"
            + " bag_fee, total_amount, first_purchase_applied, weight_g, planned_shipments,"
            + " payment_attempt_id, pg_transaction_id, approved_amount, reservation_id, confirmed_at)"
            + " VALUES (?,?,?,?,?,1,'SINGLE','CANCEL_ITEM','ADDR-1',1,1,20000,4000,4000,'BASE',100,"
            + "24100,false,1000,1,'PAY-1','PG-1',24100,'RSV-1',?)",
        orderId,
        "ACC-PG",
        "DRF-" + orderId,
        "MFC-PG",
        status,
        now);
    lineRow(orderId, 1, q1);
    lineRow(orderId, 2, q2);
    return orderId;
  }

  private void lineRow(String orderId, int no, int q) {
    jdbc.update(
        "INSERT INTO customer_order_line (order_line_id, order_id, line_no, sku, units_per_sku,"
            + " quantity, unit_price, line_amount, weight_g, original_qty, unfulfilled_qty)"
            + " VALUES (?,?,?,?,1,?,1000,?,100,?,?)",
        orderId + "-L" + no,
        orderId,
        no,
        "E-0000000" + no,
        q,
        1000L * q,
        q,
        q);
  }

  private static Map<String, Object> line(String orderLineId, int qty) {
    Map<String, Object> l = new LinkedHashMap<>();
    l.put("orderLineId", orderLineId);
    l.put("sku", "E-00000001");
    l.put("lot", "LOT-" + qty);
    l.put("qty", qty);
    return l;
  }

  private void handover(
      String orderId, String handoverId, String deliveryId, List<Map<String, Object>> lines) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", orderId);
    p.put("shipmentId", orderId + "-S1");
    p.put("deliveryId", deliveryId);
    p.put("packageId", "PKG-" + handoverId);
    p.put("mfcId", "MFC-PG");
    p.put("riderId", "RD-PG");
    p.put("handoverId", handoverId);
    p.put("inventoryCommitId", "IC-" + handoverId);
    p.put("lines", lines);
    p.put("handedAt", Instant.now().toString());
    String json =
        EventEnvelopeFixtures.envelope("PackageHandedOver")
            .from("mfc-fulfillment-service")
            .aggregate("Package", "PKG-" + handoverId, 2)
            .payload(p)
            .buildJson();
    kafka.send("mfc.fulfillment.v1", orderId, json).join();
  }

  private void delivered(String orderId, String deliveryId, List<Map<String, Object>> lines) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("deliveryId", deliveryId);
    p.put("orderId", orderId);
    p.put("riderId", "RD-PG");
    p.put("lines", lines);
    p.put("method", "CONTACTLESS");
    p.put("evidenceRef", "EV-1");
    p.put("deliveredAt", Instant.now().toString());
    String json =
        EventEnvelopeFixtures.envelope("DeliveryCompleted")
            .from("delivery-execution-service")
            .aggregate("Delivery", deliveryId, 7)
            .payload(p)
            .buildJson();
    kafka.send("delivery.delivery.v1", deliveryId, json).join();
  }

  private String status(String orderId) {
    return jdbc.queryForObject(
        "SELECT status FROM customer_order WHERE order_id = ?", String.class, orderId);
  }

  private int version(String orderId) {
    Integer v =
        jdbc.queryForObject(
            "SELECT version FROM customer_order WHERE order_id = ?", Integer.class, orderId);
    return v == null ? 0 : v;
  }

  private int qty(String lineId, String column) {
    Integer v =
        jdbc.queryForObject(
            "SELECT " + column + " FROM customer_order_line WHERE order_line_id = ?",
            Integer.class,
            lineId);
    return v == null ? 0 : v;
  }

  private int outbox(String orderId, String type) {
    Integer n =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM outbox_event WHERE type = ? AND aggregateid = ?",
            Integer.class,
            type,
            orderId);
    return n == null ? 0 : n;
  }

  private static void await(Supplier<Boolean> cond) throws InterruptedException {
    Instant until = Instant.now().plus(Duration.ofSeconds(40));
    while (Instant.now().isBefore(until)) {
      if (Boolean.TRUE.equals(cond.get())) {
        return;
      }
      Thread.sleep(200);
    }
    assertThat(cond.get()).as("기다린 조건").isTrue();
  }
}
