package com.pmart.search.projection;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.messaging.EventEnvelope;
import com.pmart.common.test.EventEnvelopeFixtures;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 주문 검색 투영 규칙(ADR-0103 C1) — 순서·중복·민감정보·주인 미확정. */
class OrderSearchProjectorTest {

  static final JsonMapper M = JsonMapper.builder().build();
  static final Instant NOW = Instant.parse("2026-11-30T06:00:00Z");
  static final String ORDER = "ORD-1";

  static EventEnvelope ev(String type, long version, Map<String, Object> payload) {
    Map<String, Object> p = new LinkedHashMap<>(payload);
    p.putIfAbsent("orderId", ORDER);
    return EventEnvelopeFixtures.envelope(type)
        .from("order-service")
        .aggregate("Order", ORDER, version)
        .occurredAt(Instant.parse("2026-11-30T05:00:00Z").plusSeconds(version))
        .payload(p)
        .build();
  }

  static EventEnvelope confirmed(long v) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderVersion", v);
    p.put("orderNumber", "12345678");
    p.put("accountId", "CUS-1");
    p.put("mfcId", "MFC-BJG-01");
    p.put("deliveryMode", "STANDARD");
    p.put("arrivalWindow", Map.of("start", "2026-11-30T09:00:00Z", "end", "2026-11-30T10:00:00Z"));
    p.put("itemAmount", 12000);
    p.put("totalAmount", 15000);
    p.put("paymentAttemptId", "PAY-1");
    p.put("confirmedAt", "2026-11-30T05:00:01Z");
    p.put(
        "lines",
        List.of(
            Map.of(
                "orderLineId",
                "L1",
                "sku",
                "SKU-1",
                "productName",
                "두부",
                "qty",
                2,
                "unitPrice",
                3000),
            Map.of(
                "orderLineId",
                "L2",
                "sku",
                "SKU-2",
                "productName",
                "콩나물",
                "qty",
                3,
                "unitPrice",
                2000)));
    // 이벤트에 있어도 검색 문서로 옮기지 않는 값(받는 사람·메모·PG) — 계약에는 없지만 들어와도 무시돼야 한다
    p.put("receiverName", "홍길동");
    p.put("deliveryNote", "문 앞");
    p.put("pgTransactionId", "PG-SECRET");
    return ev("OrderConfirmed", v, p);
  }

  static ObjectNode apply(JsonNode cur, EventEnvelope e) {
    return OrderSearchProjector.apply(cur, e, M, NOW);
  }

  static JsonNode line(JsonNode doc, String id) {
    for (JsonNode l : doc.path("lines")) {
      if (id.equals(l.path("orderLineId").asString())) {
        return l;
      }
    }
    throw new AssertionError("행 없음 " + id);
  }

  @Test
  void confirmedOrderBecomesAVisibleDocumentWithoutSensitiveFields() {
    ObjectNode d = apply(null, confirmed(1));
    assertThat(d.path("status").asString()).isEqualTo("CONFIRMED");
    assertThat(d.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(d.path("access").path("customerId").asString()).isEqualTo("CUS-1");
    assertThat(d.path("access").path("centerIds").get(0).asString()).isEqualTo("MFC-BJG-01");
    assertThat(d.path("totalAmount").asLong()).isEqualTo(15000);
    assertThat(line(d, "L1").path("productName").asString()).isEqualTo("두부");
    assertThat(d.path("links").path("paymentAttemptIds").get(0).asString()).isEqualTo("PAY-1");
    String all = d.toString();
    assertThat(all).doesNotContain("홍길동", "문 앞", "PG-SECRET");
  }

  @Test
  void lateConfirmedDoesNotRollBackAStatusThatCameFirst() {
    // 완료(v5)가 확정(v1)보다 먼저 왔다 — 주인을 몰라 숨김, 확정이 오면 보이되 상태는 완료 그대로
    ObjectNode d =
        apply(null, ev("OrderCompleted", 5, Map.of("completedAt", "2026-11-30T07:00:00Z")));
    assertThat(d.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(d.path("visibility").asString()).isEqualTo("PENDING_OWNER");
    d = apply(d, confirmed(1));
    assertThat(d.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(d.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(d.path("orderNumber").asString()).isEqualTo("12345678");
  }

  @Test
  void duplicateEventChangesNothing() {
    ObjectNode d = apply(null, confirmed(1));
    assertThat(apply(d, confirmed(1))).isNull();
    d = apply(d, ev("OrderPreparationStarted", 2, Map.of("startedAt", "2026-11-30T05:10:00Z")));
    assertThat(
            apply(d, ev("OrderPreparationStarted", 2, Map.of("startedAt", "2026-11-30T05:10:00Z"))))
        .isNull();
  }

  @Test
  void partialDeliveryTwiceIsNotCountedTwice() {
    ObjectNode d = apply(null, confirmed(1));
    EventEnvelope delivered =
        ev(
            "OrderPartiallyDelivered",
            3,
            Map.of(
                "deliveryId",
                "DLV-1",
                "deliveredLines",
                List.of(Map.of("orderLineId", "L1", "qty", 2))));
    d = apply(d, delivered);
    assertThat(line(d, "L1").path("deliveredQty").asInt()).isEqualTo(2);
    assertThat(apply(d, delivered)).isNull();
    assertThat(d.path("links").path("deliveryIds").get(0).asString()).isEqualTo("DLV-1");
    assertThat(d.path("status").asString()).isEqualTo("PARTIALLY_DELIVERED");
  }

  @Test
  void olderLineQuantityChangeIsIgnored() {
    ObjectNode d = apply(null, confirmed(1));
    Map<String, Object> newer = new LinkedHashMap<>();
    newer.put("orderLineId", "L2");
    newer.put("originalQty", 3);
    newer.put("cancelledBeforeShipQty", 1);
    newer.put("handedOverQty", 0);
    newer.put("unfulfilledQty", 2);
    newer.put("reason", "CANCEL_BEFORE_SHIP");
    newer.put("version", 4);
    d = apply(d, ev("OrderLineQuantityChanged", 4, newer));
    Map<String, Object> older = new LinkedHashMap<>(newer);
    older.put("cancelledBeforeShipQty", 0);
    older.put("unfulfilledQty", 3);
    older.put("version", 3);
    assertThat(apply(d, ev("OrderLineQuantityChanged", 3, older))).isNull();
    assertThat(line(d, "L2").path("cancelledBeforeShipQty").asInt()).isEqualTo(1);
    assertThat(line(d, "L2").path("unfulfilledQty").asInt()).isEqualTo(2);
  }

  @Test
  void fullCancelChangesStatusButPartialDoesNot() {
    ObjectNode d = apply(null, confirmed(1));
    d =
        apply(
            d,
            ev(
                "OrderCancelled",
                2,
                Map.of(
                    "scope",
                    "PARTIAL",
                    "lines",
                    List.of(Map.of("orderLineId", "L2", "qty", 1)),
                    "reason",
                    "x")));
    assertThat(d.path("status").asString()).isEqualTo("CONFIRMED");
    assertThat(d.path("cancelScope").asString()).isEqualTo("PARTIAL");
    d =
        apply(
            d,
            ev(
                "OrderCancelled",
                3,
                Map.of(
                    "scope", "FULL",
                    "lines", List.of(),
                    "reason", "CUSTOMER",
                    "cancelledAt", "2026-11-30T05:30:00Z",
                    "accountId", "CUS-1")));
    assertThat(d.path("status").asString()).isEqualTo("CANCELLED");
    assertThat(d.path("cancelScope").asString()).isEqualTo("FULL");
  }

  @Test
  void eventsWithoutOrderOrOtherTypesAreIgnored() {
    EventEnvelope draftExpired =
        EventEnvelopeFixtures.envelope("OrderExpired")
            .from("order-service")
            .aggregate("OrderDraft", "DRF-1", 1)
            .payload(Map.of("draftId", "DRF-1", "reason", "PRICE_EXPIRED"))
            .build();
    assertThat(OrderSearchProjector.apply(null, draftExpired, M, NOW)).isNull();
    assertThat(apply(null, ev("OrderDraftCreated", 1, Map.of()))).isNull();
  }

  static EventEnvelope statusChanged(long v, String from, String to) {
    return ev(
        "OrderStatusChanged",
        v,
        Map.of(
            "orderVersion", v,
            "status", to,
            "previousStatus", from,
            "changedAt", "2026-11-30T06:00:00Z"));
  }

  @Test
  void statusChangedCarriesStatesThatHadNoEventBefore() {
    ObjectNode d = apply(null, confirmed(1));
    d = apply(d, statusChanged(3, "PREPARING", "PARTIALLY_HANDED_OVER"));
    assertThat(d.path("status").asString()).isEqualTo("PARTIALLY_HANDED_OVER");
    d = apply(d, statusChanged(4, "PARTIALLY_HANDED_OVER", "IN_DELIVERY"));
    assertThat(d.path("status").asString()).isEqualTo("IN_DELIVERY");
    // 늦게 온 옛 변경(v3)은 되돌리지 않는다, 같은 버전의 기존 사건(준비 시작 v2)도
    assertThat(apply(d, statusChanged(3, "PREPARING", "PARTIALLY_HANDED_OVER"))).isNull();
    d = apply(d, ev("OrderPreparationStarted", 2, Map.of("startedAt", "2026-11-30T05:10:00Z")));
    assertThat(d.path("status").asString()).isEqualTo("IN_DELIVERY");
    assertThat(d.path("statusVersion").asLong()).isEqualTo(4);
  }

  @Test
  void hiddenOrderStaysHiddenAfterLaterEvents() {
    ObjectNode d = apply(null, confirmed(1));
    d = apply(d, ev("OrderCompleted", 5, Map.of("completedAt", "2026-11-30T07:00:00Z")));
    d =
        apply(
            d,
            ev(
                "OrderHidden",
                5,
                Map.of(
                    "accountId", "CUS-1", "orderVersion", 5, "hiddenAt", "2026-11-30T08:00:00Z")));
    assertThat(d.path("visibility").asString()).isEqualTo("HIDDEN");
    assertThat(d.path("status").asString()).isEqualTo("COMPLETED");
    // 반품 수량 변경 등 뒤에 오는 사건이 있어도 숨김은 그대로
    Map<String, Object> q = new LinkedHashMap<>();
    q.put("orderLineId", "L1");
    q.put("returnedQty", 1);
    q.put("version", 6);
    d = apply(d, ev("OrderLineQuantityChanged", 6, q));
    assertThat(d.path("visibility").asString()).isEqualTo("HIDDEN");
  }

  @Test
  void hiddenBeforeOwnerIsKnownIsStillHidden() {
    ObjectNode d =
        apply(
            null,
            ev(
                "OrderHidden",
                9,
                Map.of(
                    "accountId", "CUS-9", "orderVersion", 9, "hiddenAt", "2026-11-30T08:00:00Z")));
    assertThat(d.path("visibility").asString()).isEqualTo("HIDDEN");
    assertThat(d.path("access").path("customerId").asString()).isEqualTo("CUS-9");
  }

  @Test
  void sameEventOrSnapshotAfterEsRoundTripChangesNothing() throws Exception {
    // ES 에서 읽은 문서는 숫자가 int — 새로 넣은 long 과 값이 같으면 같은 문서로 본다
    ObjectNode d = apply(null, confirmed(1));
    JsonNode stored = M.readTree(d.toString());
    assertThat(apply(stored, confirmed(1))).isNull();
    JsonNode snap =
        M.readTree(
            """
            {"orderId":"ORD-1","accountId":"CUS-1","mfcId":"MFC-BJG-01","status":"COMPLETED","version":4,
             "deliveryMode":"SINGLE","itemAmount":9900,"deliveryTip":0,"bagFee":100,"totalAmount":10000,
             "confirmedAt":"2026-11-20T03:00:00Z","hidden":false,"deliveryIds":[],
             "lines":[{"orderLineId":"L1","sku":"SKU-1","productName":"두부","quantity":2,"unitPrice":3000,
               "originalQty":2,"unfulfilledQty":0,"handedOverQty":2,"cancelledBeforeShipQty":0,"deliveredQty":2}]}
            """);
    ObjectNode s1 = OrderSearchProjector.applySnapshot(null, snap, M, NOW);
    assertThat(s1.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(OrderSearchProjector.applySnapshot(M.readTree(s1.toString()), snap, M, NOW))
        .isNull();
    // 전달 수량은 줄지 않는다(배송 묶음을 모르는 이벤트가 와도)
    ObjectNode s2 =
        apply(
            M.readTree(s1.toString()),
            ev(
                "OrderPartiallyDelivered",
                5,
                Map.of(
                    "deliveryId",
                    "DLV-9",
                    "deliveredLines",
                    List.of(Map.of("orderLineId", "L1", "qty", 1)))));
    assertThat(line(s2, "L1").path("deliveredQty").asInt()).isEqualTo(2);
  }

  /**
   * 지시서 1011 §7: 새 칸(센터 이름·상품 ID·옵션 라벨·무료 수량·수량 행사)이 생기기 전에 색인된 주문을, 같은 버전의 백필 사본이 비어 있는 칸만 채운다. 상태
   * 등 바뀌는 칸은 버전 비교 그대로, 이미 있는 사본 값은 덮지 않는다.
   */
  @Test
  void sameVersionBackfillFillsOnlyMissingSnapshotFields() throws Exception {
    String base =
        """
        {"orderId":"ORD-1","accountId":"CUS-1","mfcId":"MFC-BJG-01","status":"COMPLETED","version":4,
         "deliveryMode":"SINGLE","itemAmount":9900,"deliveryTip":0,"bagFee":100,"totalAmount":10000,
         "confirmedAt":"2026-11-20T03:00:00Z","hidden":false,"deliveryIds":[]%s,
         "lines":[{"orderLineId":"L1","sku":"SKU-1","productName":"두부","quantity":2,"unitPrice":3000%s,
           "originalQty":2,"unfulfilledQty":0,"handedOverQty":2,"cancelledBeforeShipQty":0,"deliveredQty":2}]}
        """;
    JsonNode old = M.readTree(base.formatted("", ""));
    ObjectNode stored = OrderSearchProjector.applySnapshot(null, old, M, NOW);
    assertThat(stored.has("mfcName")).isFalse();
    JsonNode richer =
        M.readTree(
            base.formatted(
                ",\"mfcName\":\"1호점\",\"status2\":null",
                ",\"productId\":\"PRD-1\",\"optionLabel\":\"300g\",\"freeQuantity\":1"));
    ObjectNode filled =
        OrderSearchProjector.applySnapshot(M.readTree(stored.toString()), richer, M, NOW);
    assertThat(filled).isNotNull();
    assertThat(filled.path("mfcName").asString()).isEqualTo("1호점");
    assertThat(line(filled, "L1").path("productId").asString()).isEqualTo("PRD-1");
    assertThat(line(filled, "L1").path("optionLabel").asString()).isEqualTo("300g");
    assertThat(line(filled, "L1").path("freeQuantity").asInt()).isEqualTo(1);
    // 다시 와도 바뀌는 것 없음, 다른 값이 와도 이미 있는 사본은 덮지 않음
    assertThat(OrderSearchProjector.applySnapshot(M.readTree(filled.toString()), richer, M, NOW))
        .isNull();
    JsonNode other = M.readTree(richer.toString().replace("1호점", "다른 이름"));
    assertThat(OrderSearchProjector.applySnapshot(M.readTree(filled.toString()), other, M, NOW))
        .isNull();
  }
}
