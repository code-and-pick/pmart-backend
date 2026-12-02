package com.pmart.hybridquery.application;

import com.pmart.hybridquery.application.RagSearch.Asker;
import com.pmart.hybridquery.application.RagSearch.Exit;
import com.pmart.hybridquery.application.RagSearch.OrderCard;
import com.pmart.hybridquery.application.RagSearch.OrderStatus;
import com.pmart.hybridquery.application.RagSearch.Orders;
import com.pmart.hybridquery.application.RagSearch.Result;
import com.pmart.hybridquery.domain.OrderAnswer;
import com.pmart.hybridquery.domain.OrderPolicy;
import com.pmart.hybridquery.domain.OrderQuestion;
import com.pmart.hybridquery.domain.OrderScope;
import com.pmart.hybridquery.domain.QuestionIntent;
import com.pmart.hybridquery.infrastructure.EsOrders;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * 주문 질문 처리 — 주문 상태·내 주문 목록·고른 주문(ADR-0103 E-1, 지시서 1011 §6.1·§7·§8.3, BR-115). RagSearch 에서
 * 나눔(2026-12-01, 동작 그대로). 범위는 {@link OrderScope}(토큰만), 사본은 order-search. 문서 답이 필요하면 {@code doc} 으로
 * 문서 검색을 부른다.
 */
final class OrderQuestions {

  private static final Logger log = LoggerFactory.getLogger(RagSearch.class);

  private final EsOrders orders;
  private final String alias;
  private final int size;
  private final ClaimQuestions claims;

  OrderQuestions(EsOrders orders, String alias, int size, ClaimQuestions claims) {
    this.orders = orders;
    this.alias = alias;
    this.size = size;
    this.claims = claims;
  }

  /**
   * 주문 상태 질문(번호 또는 주문 낱말). 범위가 없으면 문서. 번호 없이 물었는데 주문이 없으면 문서 + orders NO_MATCH, 번호로 물었는데 없으면 주문 답
   * NO_MATCH.
   */
  Result byQuestion(
      Asker who, String scope, String question, OrderQuestion.Route route, Supplier<Result> doc) {
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    if (filter.isEmpty()) {
      log.info("RAG 주문 질문 범위 없음 → 문서 scope={}", scope);
      return doc.get();
    }
    long t0 = System.nanoTime();
    Map<String, Long> ms = new LinkedHashMap<>();
    List<JsonNode> hits;
    try {
      hits =
          orders.search(
              alias,
              filter.get(),
              route.orderNumber(),
              question,
              route.orderNumber() == null ? size : 1);
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 주문 검색 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      return orderOnly(ms, OrderAnswer.UNAVAILABLE, unavailable());
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    List<OrderCard> cards = hits.stream().map(OrderQuestions::card).toList();
    log.info(
        "RAG 검색 끝=ORDER scope={} 번호={} 건수={} ms={}",
        scope,
        route.orderNumber() != null,
        cards.size(),
        ms);
    if (cards.isEmpty()) {
      Orders none = new Orders(OrderStatus.NO_MATCH, List.of(), null);
      if (route.orderNumber() != null) {
        return orderOnly(ms, OrderAnswer.NO_MATCH, none);
      }
      return doc.get().withOrders(none);
    }
    return answer(hits, cards, latest(hits), ms);
  }

  /**
   * 내 주문 목록(ORDER_LIST) — 본인 범위 + 상태·기간 조건, 최근 확정 순. 0건은 정상 빈 목록(READY, 문서 검색으로 넘기지 않음). 장애는
   * UNAVAILABLE.
   */
  Result list(Asker who, String scope, QuestionIntent.OrderListQuery q) {
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    Map<String, Long> ms = new LinkedHashMap<>();
    if (filter.isEmpty()) {
      return orderOnly(
          ms,
          OrderAnswer.list(List.of(), q.label()),
          new Orders(OrderStatus.READY, List.of(), null));
    }
    List<Map<String, Object>> f = new ArrayList<>(filter.get());
    if (!q.statuses().isEmpty()) {
      f.add(Map.of("terms", Map.of("status", q.statuses())));
    }
    if (q.from() != null && q.to() != null) {
      f.add(
          Map.of(
              "range",
              Map.of("confirmedAt", Map.of("gte", q.from().toString(), "lt", q.to().toString()))));
    }
    long t0 = System.nanoTime();
    List<JsonNode> hits;
    try {
      hits = orders.recent(alias, f, size);
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 주문 목록 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      return orderOnly(ms, OrderAnswer.UNAVAILABLE, unavailable());
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    log.info(
        "RAG 검색 끝=ORDER_LIST scope={} 상태조건={} 기간조건={} 건수={} ms={}",
        scope,
        !q.statuses().isEmpty(),
        q.from() != null,
        hits.size(),
        ms);
    List<OrderCard> cards = hits.stream().map(OrderQuestions::card).toList();
    List<OrderAnswer.Item> items = hits.stream().map(OrderQuestions::item).toList();
    return orderOnly(
        ms, OrderAnswer.list(items, q.label()), new Orders(OrderStatus.READY, cards, latest(hits)));
  }

  /**
   * 고른 주문으로 묻기(BR-115). 주문 질문이면 그 주문 하나로 주문 답, 정책·방법 질문이면 문서 답 + 그 주문 상태 + 사실 묶음·그 주문의 클레임(가능 여부는
   * 단정하지 않음 — §8.3). 남의·숨긴·없는 주문은 문서 답 + NO_MATCH(있는지 드러내지 않음), 장애는 UNAVAILABLE.
   */
  Result picked(Asker who, String scope, String question, String orderId, Supplier<Result> doc) {
    boolean orderQuestion =
        OrderQuestion.route(question, who.customer()).order()
            || OrderQuestion.aboutPickedOrder(question);
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    Orders none = new Orders(OrderStatus.NO_MATCH, List.of(), null);
    if (filter.isEmpty()) {
      return doc.get().withOrders(none);
    }
    long t0 = System.nanoTime();
    Map<String, Long> ms = new LinkedHashMap<>();
    List<JsonNode> hits;
    try {
      List<Map<String, Object>> f = new ArrayList<>(filter.get());
      f.add(Map.of("term", Map.of("orderId", orderId)));
      hits = orders.recent(alias, f, 1);
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 고른 주문 검색 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      if (orderQuestion) {
        return orderOnly(ms, OrderAnswer.UNAVAILABLE, unavailable());
      }
      return doc.get().withOrders(unavailable());
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    log.info("RAG 고른 주문 scope={} 주문질문={} 찾음={} ms={}", scope, orderQuestion, !hits.isEmpty(), ms);
    if (hits.isEmpty()) {
      return doc.get().withOrders(none);
    }
    List<OrderCard> cards = hits.stream().map(OrderQuestions::card).toList();
    String asOf = hits.get(0).path("indexedAt").asString(null);
    if (orderQuestion) {
      return answer(hits, cards, asOf, ms);
    }
    return doc.get()
        .withOrders(new Orders(OrderStatus.READY, cards, asOf))
        .withOrderPolicy(
            OrderPolicy.of(question, hits.get(0), cards.get(0).productSummary(), Instant.now())
                .withClaims(claims.ofOrder(who, orderId)));
  }

  static Orders unavailable() {
    return new Orders(OrderStatus.UNAVAILABLE, List.of(), null);
  }

  private static Result orderOnly(Map<String, Long> ms, String answer, Orders o) {
    return new Result(Exit.ORDER, List.of(), RagSearch.NO_DECISION, null, 0, ms, answer, o);
  }

  private static Result answer(
      List<JsonNode> hits, List<OrderCard> cards, @Nullable String asOf, Map<String, Long> ms) {
    List<OrderAnswer.Item> items = hits.stream().map(OrderQuestions::item).toList();
    return orderOnly(ms, OrderAnswer.answer(items), new Orders(OrderStatus.READY, cards, asOf));
  }

  /** 사본 색인 시각 중 가장 늦은 것. */
  static @Nullable String latest(List<JsonNode> hits) {
    return hits.stream()
        .map(h -> h.path("indexedAt").asString(null))
        .filter(Objects::nonNull)
        .max(String::compareTo)
        .orElse(null);
  }

  /** "첫 상품 외 N건". */
  static @Nullable String productSummary(JsonNode lines) {
    String first = lines.path(0).path("productName").asString(null);
    return first == null
        ? null
        : lines.size() > 1 ? first + " 외 " + (lines.size() - 1) + "건" : first;
  }

  private static OrderAnswer.Item item(JsonNode h) {
    return new OrderAnswer.Item(
        h.path("orderNumber").asString(null),
        h.path("status").asString(""),
        h.path("lines").path(0).path("productName").asString(null),
        h.path("lines").size(),
        instant(h.path("arrivalWindow").path("start").asString(null)),
        instant(h.path("arrivalWindow").path("end").asString(null)),
        instant(h.path("completedAt").asString(null)));
  }

  private static OrderCard card(JsonNode h) {
    return new OrderCard(
        h.path("orderId").asString(""),
        h.path("orderNumber").asString(null),
        h.path("status").asString(""),
        OrderAnswer.label(h.path("status").asString("")),
        productSummary(h.path("lines")),
        h.path("arrivalWindow").path("start").asString(null),
        h.path("arrivalWindow").path("end").asString(null),
        h.path("totalAmount").isNumber() ? h.path("totalAmount").asLong() : null,
        h.path("confirmedAt").asString(null));
  }

  private static @Nullable Instant instant(@Nullable String s) {
    try {
      return s == null ? null : Instant.parse(s);
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
