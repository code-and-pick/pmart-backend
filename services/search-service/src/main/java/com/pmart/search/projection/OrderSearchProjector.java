package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelope;
import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 주문 이벤트(order.order.v1) 하나를 주문 검색 문서(order-search, 주문 1건 = 문서 1건)에 적용하는 순수 함수 — ADR-0103 C1, 단계 C
 * 설계 docs/rag/planning/2026-11-30-stage-c-search-model-design.md §1~§5. ES·Kafka 를 모른다(시험하기 쉽게).
 *
 * <p>순서·중복에 안전한 규칙(이벤트가 늦거나 두 번 와도 같은 결과):
 *
 * <ul>
 *   <li>상태: 이벤트 버전(봉투 aggregateVersion, OrderConfirmed·OrderCancelled 는 payload orderVersion 이 있으면
 *       그것)이 지금 statusVersion 보다 클 때만 바꾼다.
 *   <li>기본 정보(주문번호·센터·금액·행 이름·단가): OrderConfirmed 의 버전이 baseVersion 보다 클 때만.
 *   <li>행 수량(출고 전 취소·인계·미이행): OrderLineQuantityChanged 의 행 version 이 그 행의 lineVersion 보다 클 때만(절대값으로
 *       덮음).
 *   <li>배송 수량: 배송 ID 를 열쇠로 둔다(같은 OrderPartiallyDelivered 가 두 번 와도 두 번 더하지 않음) — 행 deliveredQty 는 그
 *       합.
 * </ul>
 *
 * <p>상태: OrderStatusChanged(O-15, 2026-11-30 — 상태가 바뀔 때마다, PARTIALLY_HANDED_OVER·IN_DELIVERY 포함)의
 * status 를 그대로 쓴다. 그 전의 사건(종류로 정한 상태)도 같은 버전 규칙이라 함께 와도 어긋나지 않는다(같은 버전이면 먼저 온 것 그대로 — 둘의 상태는 같다).
 * 투영이 수량으로 상태를 다시 계산하지 않는다.
 *
 * <p>숨김: OrderHidden 이 오면 visibility = HIDDEN(고객 질문에서 제외, 운영 역할만 — 단계 C 설계 §2). 되돌리기가 없어 한 번 숨기면
 * 계속.
 *
 * <p>접근 범위: access.customerId(주문 계정)·centerIds(MFC). 계정을 모르면(OrderConfirmed·OrderCancelled 를 아직 못
 * 받음 — 보존 7일보다 오래된 주문 등) visibility = PENDING_OWNER(검색되지 않음). 받는 사람·주소·전화·배송 메모·PG 거래번호는 이벤트에도 없고
 * 넣지 않는다.
 */
public final class OrderSearchProjector {

  /** 이 투영이 다루는 주문 이벤트. 그 밖은 무시한다. */
  public static final Set<String> EVENTS =
      Set.of(
          "OrderConfirmed",
          "OrderPreparationStarted",
          "OrderPartiallyDelivered",
          "OrderCompleted",
          "OrderCancelled",
          "OrderLineQuantityChanged",
          "OrderExpired",
          "OrderStatusChanged",
          "OrderHidden");

  static final int SCHEMA_VERSION = 1;

  private OrderSearchProjector() {}

  /** 문서 ID(= 주문 ID). 주문 ID 가 없는 이벤트(초안 만료 등)는 null. */
  public static @Nullable String orderId(EventEnvelope e) {
    String id = e.payload().path("orderId").asString(null);
    return id == null || id.isBlank() ? null : id;
  }

  /**
   * @param current 지금 문서(_source) — 없으면 null
   * @return 새 문서, 바꿀 것이 없으면(중복·옛 이벤트) null
   */
  public static @Nullable ObjectNode apply(
      @Nullable JsonNode current, EventEnvelope e, ObjectMapper mapper, Instant now) {
    String orderId = orderId(e);
    if (orderId == null || !EVENTS.contains(e.eventType())) {
      return null;
    }
    ObjectNode doc = current == null ? base(orderId, mapper) : (ObjectNode) current.deepCopy();
    JsonNode p = e.payload();
    long v = e.aggregateVersion();
    switch (e.eventType()) {
      case "OrderConfirmed" -> {
        long ov = p.path("orderVersion").asLong(v);
        if (ov > doc.path("baseVersion").asLong(-1)) {
          copyText(p, doc, "orderNumber");
          copyText(p, doc, "mfcId");
          copyText(p, doc, "deliveryMode");
          if (p.path("arrivalWindow").isObject()) {
            ObjectNode w = mapper.createObjectNode();
            copyText(p.path("arrivalWindow"), w, "start");
            copyText(p.path("arrivalWindow"), w, "end");
            doc.set("arrivalWindow", w);
          }
          for (String f : new String[] {"itemAmount", "deliveryTip", "bagFee", "totalAmount"}) {
            if (p.path(f).isNumber()) {
              doc.put(f, p.path(f).asLong());
            }
          }
          copyText(p, doc, "confirmedAt");
          copyText(p, doc, "mfcName"); // 지시서 1011 §7 — 고객 주문 목록
          for (JsonNode l : p.path("lines")) {
            ObjectNode line = line(doc, l.path("orderLineId").asString(""), mapper);
            copyText(l, line, "sku");
            copyText(l, line, "productName");
            copyText(l, line, "productId");
            copyText(l, line, "optionLabel");
            copyText(l, line, "offerPromotionId");
            if (l.path("freeQuantity").isNumber()) {
              line.put("freeQuantity", l.path("freeQuantity").asInt());
            }
            if (l.path("qty").isNumber()) {
              line.put("qty", l.path("qty").asInt());
            }
            if (l.path("unitPrice").isNumber()) {
              line.put("unitPrice", l.path("unitPrice").asLong());
            }
          }
          owner(doc, p.path("accountId").asString(null), p.path("mfcId").asString(null), mapper);
          addLink(doc, "paymentAttemptIds", p.path("paymentAttemptId").asString(null), mapper);
          doc.put("baseVersion", ov);
        }
        status(doc, "CONFIRMED", ov);
      }
      case "OrderPreparationStarted" -> {
        copyText(p, doc, "startedAt", "preparationStartedAt");
        status(doc, "PREPARING", p.path("orderVersion").asLong(v));
      }
      case "OrderPartiallyDelivered" -> {
        String deliveryId = p.path("deliveryId").asString("");
        ObjectNode deliveries = obj(doc, "deliveries", mapper);
        deliveries.set(deliveryId, p.path("deliveredLines").deepCopy());
        addLink(doc, "deliveryIds", deliveryId, mapper);
        recomputeDelivered(doc);
        status(doc, "PARTIALLY_DELIVERED", v);
      }
      case "OrderCompleted" -> {
        copyText(p, doc, "completedAt");
        for (JsonNode d : p.path("deliveryIds")) {
          addLink(doc, "deliveryIds", d.asString(null), mapper);
        }
        status(doc, "COMPLETED", p.path("orderVersion").asLong(v));
      }
      case "OrderCancelled" -> {
        long ov = p.path("orderVersion").asLong(v);
        owner(doc, p.path("accountId").asString(null), null, mapper);
        addLink(doc, "claimIds", p.path("claimId").asString(null), mapper);
        if ("FULL".equals(p.path("scope").asString(""))) {
          copyText(p, doc, "cancelledAt");
          doc.put("cancelScope", "FULL");
          String reason = p.path("cancelReason").asString(p.path("reason").asString(null));
          if (reason != null) {
            doc.put("cancelReason", reason);
          }
          status(doc, "CANCELLED", ov);
        } else if (!doc.has("cancelScope")) {
          doc.put("cancelScope", "PARTIAL"); // 행 수량은 OrderLineQuantityChanged 가 준다
        }
      }
      case "OrderLineQuantityChanged" -> {
        ObjectNode line = line(doc, p.path("orderLineId").asString(""), mapper);
        long lv = p.path("version").asLong(v);
        if (lv > line.path("lineVersion").asLong(-1)) {
          copyText(p, line, "sku");
          for (String f :
              new String[] {"cancelledBeforeShipQty", "handedOverQty", "unfulfilledQty"}) {
            if (p.path(f).isNumber()) {
              line.put(f, p.path(f).asInt());
            }
          }
          line.put("lineVersion", lv);
        }
        addLink(doc, "claimIds", p.path("claimId").asString(null), mapper);
      }
      case "OrderExpired" -> {
        copyText(p, doc, "expiredAt");
        copyText(p, doc, "reason", "expireReason");
        status(doc, "EXPIRED", v);
      }
      case "OrderStatusChanged" -> {
        String st = p.path("status").asString(null);
        if (st != null && !st.isBlank()) {
          status(doc, st, p.path("orderVersion").asLong(v));
        }
      }
      case "OrderHidden" -> {
        owner(doc, p.path("accountId").asString(null), null, mapper);
        doc.put("visibility", "HIDDEN");
      }
      default -> {
        return null;
      }
    }
    ObjectNode versions = obj(doc, "sourceVersions", mapper);
    versions.put("order", Math.max(versions.path("order").asLong(-1), v));
    if (!"HIDDEN".equals(doc.path("visibility").asString(""))) {
      doc.put(
          "visibility",
          doc.path("access").path("customerId").isString() ? "VISIBLE" : "PENDING_OWNER");
    }
    if (e.occurredAt() != null) {
      String at = e.occurredAt().toString();
      String was = doc.path("occurredAt").asString(null);
      if (was == null || Instant.parse(was).isBefore(e.occurredAt())) {
        doc.put("occurredAt", at);
      }
    }
    if (current != null && sameDoc(doc, current)) {
      return null; // 중복·옛 이벤트 — 쓰지 않는다
    }
    doc.put("indexedAt", now.toString());
    return doc;
  }

  /**
   * 내보내기 한 건(O-14 — order-service 의 지금 상태, D-1 백필)을 문서에 적용한다. 이벤트와 같은 버전 규칙: 주문 version 이 지금
   * statusVersion·baseVersion·행 lineVersion 보다 클 때만 그 부분을 덮는다 — 같은 주문의 더 새 이벤트가 먼저 왔으면 그대로. 숨김은
   * HIDDEN 으로 (되돌리기 없음). 내보내기에도 민감정보가 없고, 계약에 있는 칸 중 색인 정의에 있는 것만 옮긴다.
   *
   * @return 새 문서, 바꿀 것이 없으면 null
   */
  public static @Nullable ObjectNode applySnapshot(
      @Nullable JsonNode current, JsonNode x, ObjectMapper mapper, Instant now) {
    String orderId = x.path("orderId").asString(null);
    if (orderId == null || orderId.isBlank()) {
      return null;
    }
    long v = x.path("version").asLong(-1);
    ObjectNode doc = current == null ? base(orderId, mapper) : (ObjectNode) current.deepCopy();
    if (v > doc.path("baseVersion").asLong(-1)) {
      copyText(x, doc, "orderNumber");
      copyText(x, doc, "mfcId");
      copyText(x, doc, "deliveryMode");
      JsonNode w = x.path("arrivalWindow");
      if (w.isObject() && w.hasNonNull("date")) {
        ObjectNode aw = mapper.createObjectNode();
        aw.put("start", seoul(w.path("date").asString(), w.path("start").asString("00:00")));
        aw.put("end", seoul(w.path("date").asString(), w.path("end").asString("24:00")));
        doc.set("arrivalWindow", aw);
      }
      for (String f : new String[] {"itemAmount", "deliveryTip", "bagFee", "totalAmount"}) {
        if (x.path(f).isNumber()) {
          doc.put(f, x.path(f).asLong());
        }
      }
      copyText(x, doc, "confirmedAt");
      copyText(x, doc, "mfcName"); // 지시서 1011 §7 — 고객 주문 목록
      for (JsonNode l : x.path("lines")) {
        ObjectNode line = line(doc, l.path("orderLineId").asString(""), mapper);
        copyText(l, line, "sku");
        copyText(l, line, "productName");
        copyText(l, line, "productId");
        copyText(l, line, "optionLabel");
        copyText(l, line, "offerPromotionId");
        if (l.path("freeQuantity").isNumber()) {
          line.put("freeQuantity", l.path("freeQuantity").asInt());
        }
        if (l.path("quantity").isNumber()) {
          line.put("qty", l.path("quantity").asInt());
        }
        if (l.path("unitPrice").isNumber()) {
          line.put("unitPrice", l.path("unitPrice").asLong());
        }
      }
      owner(doc, x.path("accountId").asString(null), x.path("mfcId").asString(null), mapper);
      addLink(doc, "paymentAttemptIds", x.path("paymentAttemptId").asString(null), mapper);
      doc.put("baseVersion", v);
    }
    // 주문 당시 사본(확정 뒤 바뀌지 않는 칸 — 센터 이름·상품 ID·옵션 라벨·무료 수량·수량 행사, 지시서 1011 §7)은 버전이 같아도
    // 비어 있으면 채운다: 칸이 생기기 전에 색인된 주문을 백필로 채우기 위함. 이미 있는 값은 덮지 않는다.
    fillIfMissing(x, doc, "mfcName");
    for (JsonNode l : x.path("lines")) {
      ObjectNode line = line(doc, l.path("orderLineId").asString(""), mapper);
      fillIfMissing(l, line, "productId");
      fillIfMissing(l, line, "optionLabel");
      fillIfMissing(l, line, "offerPromotionId");
      if (!line.has("freeQuantity") && l.path("freeQuantity").isNumber()) {
        line.put("freeQuantity", l.path("freeQuantity").asInt());
      }
    }
    for (JsonNode l : x.path("lines")) {
      ObjectNode line = line(doc, l.path("orderLineId").asString(""), mapper);
      if (v > line.path("lineVersion").asLong(-1)) {
        for (String f :
            new String[] {"cancelledBeforeShipQty", "handedOverQty", "unfulfilledQty"}) {
          if (l.path(f).isNumber()) {
            line.put(f, l.path(f).asInt());
          }
        }
        line.put("lineVersion", v);
      }
      // 전달 수량은 늘기만 한다 — 더 큰 쪽
      if (l.path("deliveredQty").asInt(0) > line.path("deliveredQty").asInt(0)) {
        line.put("deliveredQty", l.path("deliveredQty").asInt());
      }
    }
    for (JsonNode d : x.path("deliveryIds")) {
      addLink(doc, "deliveryIds", d.asString(null), mapper);
    }
    status(doc, x.path("status").asString("CONFIRMED"), v);
    if (x.path("hidden").asBoolean(false)) {
      doc.put("visibility", "HIDDEN");
    }
    ObjectNode versions = obj(doc, "sourceVersions", mapper);
    versions.put("order", Math.max(versions.path("order").asLong(-1), v));
    if (!"HIDDEN".equals(doc.path("visibility").asString(""))) {
      doc.put(
          "visibility",
          doc.path("access").path("customerId").isString() ? "VISIBLE" : "PENDING_OWNER");
    }
    if (current != null && sameDoc(doc, current)) {
      return null;
    }
    doc.put("indexedAt", now.toString());
    return doc;
  }

  /** 도착 날짜(서울)·"HH:mm"(24:00 = 다음 날 0시) → ISO 시각. */
  static String seoul(String date, String hhmm) {
    java.time.LocalDate d = java.time.LocalDate.parse(date);
    java.time.ZoneId z = java.time.ZoneId.of("Asia/Seoul");
    if ("24:00".equals(hhmm)) {
      return d.plusDays(1).atStartOfDay(z).toInstant().toString();
    }
    return d.atTime(java.time.LocalTime.parse(hhmm)).atZone(z).toInstant().toString();
  }

  private static ObjectNode base(String orderId, ObjectMapper mapper) {
    ObjectNode d = mapper.createObjectNode();
    d.put("entityType", "ORDER");
    d.put("entityId", orderId);
    d.put("sourceService", "order-service");
    d.put("schemaVersion", SCHEMA_VERSION);
    d.put("orderId", orderId);
    d.set("lines", mapper.createArrayNode());
    return d;
  }

  private static void status(ObjectNode doc, String status, long version) {
    if (version > doc.path("statusVersion").asLong(-1)) {
      doc.put("status", status);
      doc.put("statusVersion", version);
    }
  }

  /** 계정·센터를 처음 알게 되면 채운다(이미 있으면 그대로 — 주문의 주인은 바뀌지 않는다). */
  private static void owner(
      ObjectNode doc, @Nullable String customerId, @Nullable String mfcId, ObjectMapper mapper) {
    ObjectNode access = obj(doc, "access", mapper);
    if (customerId != null && !customerId.isBlank() && !access.path("customerId").isString()) {
      access.put("customerId", customerId);
    }
    if (mfcId != null && !mfcId.isBlank()) {
      ArrayNode centers =
          access.path("centerIds").isArray()
              ? (ArrayNode) access.get("centerIds")
              : mapper.createArrayNode();
      boolean has = false;
      for (JsonNode c : centers) {
        has |= mfcId.equals(c.asString());
      }
      if (!has) {
        centers.add(mfcId);
      }
      access.set("centerIds", centers);
    }
  }

  private static ObjectNode line(ObjectNode doc, String orderLineId, ObjectMapper mapper) {
    ArrayNode lines =
        doc.path("lines").isArray() ? (ArrayNode) doc.get("lines") : mapper.createArrayNode();
    doc.set("lines", lines);
    for (JsonNode l : lines) {
      if (orderLineId.equals(l.path("orderLineId").asString())) {
        return (ObjectNode) l;
      }
    }
    ObjectNode l = mapper.createObjectNode();
    l.put("orderLineId", orderLineId);
    lines.add(l);
    return l;
  }

  private static void recomputeDelivered(ObjectNode doc) {
    java.util.Map<String, Integer> sum = new java.util.HashMap<>();
    for (JsonNode lines : doc.path("deliveries")) {
      for (JsonNode l : lines) {
        sum.merge(l.path("orderLineId").asString(""), l.path("qty").asInt(0), Integer::sum);
      }
    }
    for (JsonNode l : doc.path("lines")) {
      Integer q = sum.get(l.path("orderLineId").asString(""));
      // 백필(내보내기)이 준 누계보다 줄이지 않는다 — 배송 묶음 목록이 보존 기간 밖 배송을 모를 수 있다(전달 수량은 늘기만 한다)
      if (q != null && q > l.path("deliveredQty").asInt(0)) {
        ((ObjectNode) l).put("deliveredQty", q);
      }
    }
  }

  private static void addLink(
      ObjectNode doc, String field, @Nullable String value, ObjectMapper mapper) {
    if (value == null || value.isBlank()) {
      return;
    }
    ObjectNode links = obj(doc, "links", mapper);
    ArrayNode arr =
        links.path(field).isArray() ? (ArrayNode) links.get(field) : mapper.createArrayNode();
    for (JsonNode x : arr) {
      if (value.equals(x.asString())) {
        return;
      }
    }
    arr.add(value);
    links.set(field, arr);
  }

  private static ObjectNode obj(ObjectNode doc, String field, ObjectMapper mapper) {
    if (!doc.path(field).isObject()) {
      doc.set(field, mapper.createObjectNode());
    }
    return (ObjectNode) doc.get(field);
  }

  private static void fillIfMissing(JsonNode from, ObjectNode to, String field) {
    if (!to.hasNonNull(field)) {
      copyText(from, to, field);
    }
  }

  private static void copyText(JsonNode from, ObjectNode to, String field) {
    copyText(from, to, field, field);
  }

  private static void copyText(JsonNode from, ObjectNode to, String field, String as) {
    String s = from.path(field).asString(null);
    if (s != null && !s.isBlank()) {
      to.put(as, s);
    }
  }

  /**
   * indexedAt 을 뺀 내용이 같은가 — JSON 글자로 비교한다(ES 에서 읽은 숫자는 int, 새로 넣은 숫자는 long 이라 노드 비교는 값이 같아도 다르다고 본다
   * — 2026-11-30 백필 시험에서 같은 내보내기를 다시 넣을 때 바꾼 것으로 센 원인).
   */
  private static boolean sameDoc(JsonNode a, JsonNode b) {
    return withoutIndexedAt(a).toString().equals(withoutIndexedAt(b).toString());
  }

  private static JsonNode withoutIndexedAt(JsonNode d) {
    ObjectNode c = (ObjectNode) d.deepCopy();
    c.remove("indexedAt");
    return c;
  }
}
