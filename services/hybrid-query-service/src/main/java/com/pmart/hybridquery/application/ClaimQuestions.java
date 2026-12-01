package com.pmart.hybridquery.application;

import com.pmart.hybridquery.application.RagSearch.Asker;
import com.pmart.hybridquery.application.RagSearch.Claims;
import com.pmart.hybridquery.application.RagSearch.Exit;
import com.pmart.hybridquery.application.RagSearch.OrderStatus;
import com.pmart.hybridquery.application.RagSearch.Result;
import com.pmart.hybridquery.domain.ClaimAnswer;
import com.pmart.hybridquery.infrastructure.EsOrders;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * 클레임(취소·반품·교환) 질문 처리(2026-12-01 지시서 1011 클레임 연결 — RagSearch 에서 나눔, 동작 그대로). 범위는 {@link
 * ClaimAnswer#scope}, 사본은 claim-search.
 */
final class ClaimQuestions {

  private static final Logger log = LoggerFactory.getLogger(RagSearch.class);

  private final EsOrders orders;

  ClaimQuestions(EsOrders orders) {
    this.orders = orders;
  }

  /**
   * 내 취소·반품·교환 진행(CLAIM_STATUS). 클레임을 보지 않는 주체·주문번호 없는 직원이면 null(문서 검색으로 — 어느 고객 것인지 모른 채 섞인 최근 목록을
   * 주지 않는다). 0건은 정상 빈 목록, 장애는 UNAVAILABLE.
   */
  @Nullable Result status(Asker who, String scope, @Nullable String orderNumber) {
    var filter = ClaimAnswer.scope(who.customer(), who.subject(), who.roles());
    if (filter.isEmpty() || (!who.customer() && orderNumber == null)) {
      return null;
    }
    List<Map<String, Object>> f = new ArrayList<>(filter.get());
    if (orderNumber != null) {
      f.add(Map.of("term", Map.of("orderNumber", orderNumber)));
    }
    Map<String, Long> ms = new LinkedHashMap<>();
    long t0 = System.nanoTime();
    List<JsonNode> hits;
    try {
      hits = orders.claims(f, 5);
    } catch (RuntimeException e) {
      ms.put("claims", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 클레임 조회 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      return new Result(
              Exit.ORDER, List.of(), RagSearch.NO_DECISION, null, 0, ms, ClaimAnswer.UNAVAILABLE)
          .withClaims(new Claims(OrderStatus.UNAVAILABLE, List.of(), null));
    }
    ms.put("claims", (System.nanoTime() - t0) / 1_000_000);
    List<ClaimAnswer.Brief> items = hits.stream().map(ClaimQuestions::brief).toList();
    log.info("RAG 검색 끝=CLAIM_STATUS scope={} 건수={} ms={}", scope, items.size(), ms);
    return new Result(
            Exit.ORDER, List.of(), RagSearch.NO_DECISION, null, 0, ms, ClaimAnswer.answer(items))
        .withClaims(new Claims(OrderStatus.READY, items, OrderQuestions.latest(hits)));
  }

  /** 고른 주문의 클레임(같은 범위) — 못 읽으면 null(사실 묶음은 그대로). */
  @Nullable List<ClaimAnswer.Brief> ofOrder(Asker who, String orderId) {
    var filter = ClaimAnswer.scope(who.customer(), who.subject(), who.roles());
    if (filter.isEmpty()) {
      return null;
    }
    try {
      List<Map<String, Object>> f = new ArrayList<>(filter.get());
      f.add(Map.of("term", Map.of("orderId", orderId)));
      return orders.claims(f, 10).stream().map(ClaimQuestions::brief).toList();
    } catch (RuntimeException e) {
      log.warn("RAG 고른 주문 클레임 조회 실패 — {}", e.getClass().getSimpleName());
      return null;
    }
  }

  static ClaimAnswer.Brief brief(JsonNode h) {
    String type = h.path("type").asString("");
    String state = h.path("state").asString("");
    String refund = h.path("refundState").asString(null);
    return new ClaimAnswer.Brief(
        h.path("claimId").asString(""),
        h.path("claimSeq").isNumber() ? h.path("claimSeq").asInt() : null,
        h.path("orderNumber").asString(null),
        type,
        ClaimAnswer.TYPES.getOrDefault(type, type),
        state,
        ClaimAnswer.STATES.getOrDefault(state, "확인 중"),
        h.path("openedAt").asString(null),
        h.path("returnDeadlineAt").asString(null),
        refund,
        refund == null ? null : ClaimAnswer.REFUNDS.get(refund),
        OrderQuestions.productSummary(h.path("lines")));
  }
}
