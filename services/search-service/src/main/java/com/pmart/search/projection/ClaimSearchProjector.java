package com.pmart.search.projection;

import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 클레임 검색 문서(claim-search, 2026-12-01 지시서 1011 클레임 연결 — 사용자 "추천대로"). claim-service 내보내기 한 건(지금 값)과
 * 주문 검색 문서(order-search)로 만든다 — 순수 함수. 고객·센터 범위는 <b>주문 사본에서 복사</b>한다(클레임 사건에는 취소·교환의 고객이 없다). 주문
 * 사본이 없거나 고객을 모르면 {@code visibility = PENDING_LINK}·{@code linked = false} — 고객에게 보이지 않는다(지시서
 * §7-8), 다시 맞추기가 나중에 잇는다. 주문을 고객이 숨겼으면(HIDDEN) 클레임도 고객 화면에서 같이 숨긴다.
 */
public final class ClaimSearchProjector {

  /** claim-search 를 다시 읽게 하는 사건(order.claim.v1 — claimId 가 있는 것). */
  static final Set<String> EVENTS =
      Set.of(
          "ClaimOpened",
          "ClaimDecided",
          "ClaimClosed",
          "ReturnPickupRequested",
          "ReturnPickedUp",
          "ReturnPickupFailed",
          "ReturnDelivered",
          "ReturnItemReceived",
          "ReturnRecoveryFailed",
          "ReturnFeePaymentRequested",
          "RefundIntentCreated",
          "ExchangeReshipmentApproved");

  static final String[] TEXT_FIELDS = {
    "claimId",
    "orderId",
    "type",
    "state",
    "reason",
    "openedAt",
    "decidedAt",
    "closedAt",
    "returnDeadlineAt",
    "pickupState",
    "refundState"
  };

  static final String[] LINE_TEXT_FIELDS = {
    "orderLineId", "sku", "productName", "optionLabel", "decision"
  };

  private ClaimSearchProjector() {}

  /**
   * @param current 지금 색인 문서(없으면 null)
   * @param item 내보내기 한 건(또는 다시 맞추기 때 지금 색인 문서)
   * @param order 주문 검색 문서(없으면 null)
   * @return 새 문서, 바꿀 것이 없으면 null(옛 판·같은 판에 연결도 같음)
   */
  public static @Nullable ObjectNode build(
      @Nullable JsonNode current,
      JsonNode item,
      @Nullable JsonNode order,
      ObjectMapper mapper,
      Instant now) {
    long v = item.path("version").asLong(-1);
    String customer = order == null ? null : order.path("access").path("customerId").asString(null);
    boolean linked = customer != null && !customer.isBlank();
    String visibility;
    if (!linked) {
      visibility = "PENDING_LINK";
    } else if ("HIDDEN".equals(order.path("visibility").asString(""))) {
      visibility = "HIDDEN";
    } else {
      visibility = "VISIBLE";
    }
    if (current != null) {
      long cv = current.path("version").asLong(-1);
      if (cv > v) {
        return null; // 옛 판
      }
      if (cv == v
          && current.path("linked").asBoolean(false) == linked
          && visibility.equals(current.path("visibility").asString(""))) {
        return null; // 같은 판·같은 연결
      }
    }
    ObjectNode d = mapper.createObjectNode();
    for (String f : TEXT_FIELDS) {
      String s = item.path(f).asString(null);
      if (s != null) {
        d.put(f, s);
      }
    }
    if (item.path("claimSeq").isNumber()) {
      d.put("claimSeq", item.path("claimSeq").asInt());
    }
    d.put("version", v);
    ArrayNode lines = d.putArray("lines");
    for (JsonNode l : item.path("lines")) {
      ObjectNode x = lines.addObject();
      for (String f : LINE_TEXT_FIELDS) {
        String s = l.path(f).asString(null);
        if (s != null) {
          x.put(f, s);
        }
      }
      x.put("requestedQty", l.path("requestedQty").asInt(0));
      if (l.path("approvedQty").isNumber()) {
        x.put("approvedQty", l.path("approvedQty").asInt());
      }
    }
    if (order != null && order.hasNonNull("orderNumber")) {
      d.put("orderNumber", order.path("orderNumber").asString());
    }
    ObjectNode access = d.putObject("access");
    if (linked) {
      access.put("customerId", customer);
    }
    ArrayNode centers = access.putArray("centerIds");
    if (order != null) {
      order.path("access").path("centerIds").forEach(c -> centers.add(c.asString()));
    }
    d.put("linked", linked);
    d.put("visibility", visibility);
    d.put("indexedAt", now.toString());
    return d;
  }
}
