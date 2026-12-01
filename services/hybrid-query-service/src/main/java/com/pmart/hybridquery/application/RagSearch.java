package com.pmart.hybridquery.application;

import com.pmart.hybridquery.domain.OrderAnswer;
import com.pmart.hybridquery.domain.OrderQuestion;
import com.pmart.hybridquery.domain.OrderScope;
import com.pmart.hybridquery.domain.QuestionIntent;
import com.pmart.hybridquery.domain.SearchConfidenceEvaluator;
import com.pmart.hybridquery.domain.SearchConfidenceEvaluator.Decision;
import com.pmart.hybridquery.domain.SearchHit;
import com.pmart.hybridquery.infrastructure.EsOrders;
import com.pmart.hybridquery.infrastructure.EsRag;
import com.pmart.hybridquery.infrastructure.OllamaAnswer;
import com.pmart.hybridquery.infrastructure.VectorClient;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 질문 검색 흐름(ADR-0099, ES-First 계획 §2-1):
 *
 * <ol>
 *   <li>ES BM25(범위 색인) — 운영자면 POLICY 점수 ×policyBoost 로 다시 정렬(정렬에만).
 *   <li>{@link SearchConfidenceEvaluator} 가 <b>원래 점수</b>로 판정 — 안전하면 <b>ES 에서 끝</b>(상위 cards 카드, 모델
 *       호출 없음).
 *   <li>아니면 embedding-service 벡터 검색 → BM25 와 RRF → 벡터 1위 코사인 &lt; noAnswerCosine 이면 <b>답변 불가</b>,
 *       아니면 상위 cards 근거. ③ 생성이 켜져 있고 직원 범위이면 <b>여기(HYBRID)에서만</b> 근거로 답을 만든다(실패하면 근거만).
 * </ol>
 *
 * 질문 원문은 로그에 남기지 않는다(경로·판정·건수·시간만).
 */
@Service
public class RagSearch {

  private static final Logger log = LoggerFactory.getLogger(RagSearch.class);

  /** 끝난 곳. */
  public enum Exit {
    ES,
    HYBRID,
    NO_ANSWER,
    /** 주문 질문을 주문 검색 색인에서 끝냈다(ADR-0103 E-1). */
    ORDER
  }

  /** 묻는 사람(토큰 주체에서만 — 요청 본문의 범위는 받지 않는다). */
  public record Asker(boolean customer, String subject, List<String> roles, List<String> centers) {}

  /** 주문 질문 결과(단계 C 설계 §7 — UNAVAILABLE 은 0건으로 바꾸지 않는다). */
  public enum OrderStatus {
    READY,
    NO_MATCH,
    UNAVAILABLE
  }

  /** 화면에 보이는 주문 한 줄(민감정보 없음 — 색인에도 없다). */
  public record OrderCard(
      String orderId,
      @Nullable String orderNumber,
      String status,
      String statusLabel,
      @Nullable String productSummary,
      @Nullable String arrivalStart,
      @Nullable String arrivalEnd,
      @Nullable Long totalAmount,
      @Nullable String confirmedAt) {}

  /**
   * @param asOf 색인 반영 시각(찾은 문서 중 가장 늦은 indexedAt)
   */
  public record Orders(OrderStatus status, List<OrderCard> items, @Nullable String asOf) {}

  /** 결과. */
  /** 클레임(취소·반품·교환) 진행 — 2026-12-01 지시서 1011 클레임 연결. asOf = 사본 색인 시각(가장 늦은 것). */
  public record Claims(
      OrderStatus status,
      List<com.pmart.hybridquery.domain.ClaimAnswer.Brief> items,
      @Nullable String asOf) {}

  public record Result(
      Exit exit,
      List<SearchHit> evidence,
      Decision decision,
      @Nullable Double vectorTop1Cosine,
      int embeddingCalls,
      Map<String, Long> millis,
      @Nullable String answer,
      @Nullable Orders orders,
      com.pmart.hybridquery.domain.OrderPolicy.@Nullable Result orderPolicy,
      ProductCompare.@Nullable Comparison comparison,
      @Nullable Claims claims) {

    public Result(
        Exit exit,
        List<SearchHit> evidence,
        Decision decision,
        @Nullable Double vectorTop1Cosine,
        int embeddingCalls,
        Map<String, Long> millis,
        @Nullable String answer,
        @Nullable Orders orders) {
      this(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          orders,
          null,
          null,
          null);
    }

    public Result(
        Exit exit,
        List<SearchHit> evidence,
        Decision decision,
        @Nullable Double vectorTop1Cosine,
        int embeddingCalls,
        Map<String, Long> millis,
        @Nullable String answer) {
      this(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          null,
          null,
          null,
          null);
    }

    Result withOrders(@Nullable Orders o) {
      return new Result(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          o,
          orderPolicy,
          comparison,
          claims);
    }

    /** 고른 주문 + 정책 질문의 사실 묶음(지시서 1011 §8.3). */
    Result withOrderPolicy(com.pmart.hybridquery.domain.OrderPolicy.@Nullable Result p) {
      return new Result(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          orders,
          p,
          comparison,
          claims);
    }

    /** 상품 비교표(지시서 1011 §8.2). */
    Result withComparison(ProductCompare.@Nullable Comparison c) {
      return new Result(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          orders,
          orderPolicy,
          c,
          claims);
    }

    /** 클레임 진행(2026-12-01). */
    Result withClaims(@Nullable Claims c) {
      return new Result(
          exit,
          evidence,
          decision,
          vectorTop1Cosine,
          embeddingCalls,
          millis,
          answer,
          orders,
          orderPolicy,
          comparison,
          c);
    }
  }

  private final EsRag es;
  private final VectorClient vectors;
  private final RagQueryProperties props;
  private final SearchConfidenceEvaluator evaluator;
  private final OllamaAnswer generator;
  private final @Nullable EsOrders orders;
  private @Nullable ProductCompare compare;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void setCompare(@Nullable ProductCompare compare) {
    this.compare = compare;
  }

  public RagSearch(
      EsRag es, VectorClient vectors, RagQueryProperties props, OllamaAnswer generator) {
    this(es, vectors, props, generator, null);
  }

  @org.springframework.beans.factory.annotation.Autowired
  public RagSearch(
      EsRag es,
      VectorClient vectors,
      RagQueryProperties props,
      OllamaAnswer generator,
      @Nullable EsOrders orders) {
    this.orders = orders;
    this.es = es;
    this.vectors = vectors;
    this.props = props;
    this.generator = generator;
    this.evaluator = new SearchConfidenceEvaluator(props.minCoverage(), props.minRelGap());
  }

  /** 돌려주는 카드에 본문을 붙인다(화면이 근거를 읽게). */
  private List<SearchHit> withContents(String alias, List<SearchHit> cards) {
    Map<String, String> text = es.contents(alias, cards.stream().map(SearchHit::chunkId).toList());
    return cards.stream().map(h -> h.withContent(text.get(h.chunkId()))).toList();
  }

  /** 주문으로 끝낸 응답의 판정 칸(문서 판정이 아님). */
  static final Decision NO_DECISION =
      new Decision(false, "ORDER", new SearchConfidenceEvaluator.Features(0, 0, 0, 0, 0, 0, 0));

  /**
   * 화면용(토큰 주체) — 주문 질문이면 주문 검색 색인 먼저(ADR-0103 E-1), 아니면 문서 검색. 주문 질문 규칙은 {@link OrderQuestion}, 범위는
   * {@link OrderScope}(토큰만). 번호 없이 물었는데 주문이 없으면 문서 검색으로 넘어간다(주문 결과 NO_MATCH 를 함께).
   */
  public Result searchFor(Asker who, String question) {
    return searchFor(who, question, question);
  }

  /** 이어 묻기(BR-115 ①, 2026-12-01): 주문 질문 판별·주문 검색은 지금 질문(question)으로, 문서 검색은 앞 질문을 붙인 docQuery 로. */
  public Result searchFor(Asker who, String question, String docQuery) {
    String scope = who.customer() ? "CUSTOMER" : "OPERATOR";
    if (compare != null
        && QuestionIntent.classify(
                    question,
                    who.customer(),
                    false,
                    java.time.LocalDate.now(QuestionIntent.SEOUL_ZONE))
                .intent()
            == QuestionIntent.Intent.PRODUCT_COMPARE) {
      return search(scope, docQuery).withComparison(compare.compare(question));
    }
    if (!props.ordersEnabled() || orders == null) {
      return search(scope, docQuery);
    }
    QuestionIntent.Classified intent =
        QuestionIntent.classify(
            question, who.customer(), false, java.time.LocalDate.now(QuestionIntent.SEOUL_ZONE));
    if (intent.intent() == QuestionIntent.Intent.ORDER_LIST) {
      return orderList(who, scope, intent.listQuery());
    }
    if (intent.intent() == QuestionIntent.Intent.CLAIM_STATUS) {
      Result r = claimStatus(who, scope, intent.orderNumber());
      if (r != null) {
        return r;
      }
    }
    OrderQuestion.Route route = OrderQuestion.route(question, who.customer());
    if (!route.order()) {
      return search(scope, docQuery);
    }
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    if (filter.isEmpty()) {
      log.info("RAG 주문 질문 범위 없음 → 문서 scope={}", scope);
      return search(scope, docQuery);
    }
    long t0 = System.nanoTime();
    Map<String, Long> ms = new LinkedHashMap<>();
    List<JsonNode> hits;
    try {
      hits =
          orders.search(
              props.orders().alias(),
              filter.get(),
              route.orderNumber(),
              question,
              route.orderNumber() == null ? props.orders().size() : 1);
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 주문 검색 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      return new Result(
          Exit.ORDER,
          List.of(),
          NO_DECISION,
          null,
          0,
          ms,
          OrderAnswer.UNAVAILABLE,
          new Orders(OrderStatus.UNAVAILABLE, List.of(), null));
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    List<OrderCard> cards = hits.stream().map(RagSearch::card).toList();
    String asOf =
        hits.stream()
            .map(h -> h.path("indexedAt").asString(null))
            .filter(java.util.Objects::nonNull)
            .max(String::compareTo)
            .orElse(null);
    log.info(
        "RAG 검색 끝=ORDER scope={} 번호={} 건수={} ms={}",
        scope,
        route.orderNumber() != null,
        cards.size(),
        ms);
    if (cards.isEmpty()) {
      Orders none = new Orders(OrderStatus.NO_MATCH, List.of(), null);
      if (route.orderNumber() != null) {
        return new Result(
            Exit.ORDER, List.of(), NO_DECISION, null, 0, ms, OrderAnswer.NO_MATCH, none);
      }
      return search(scope, docQuery).withOrders(none);
    }
    return orderAnswer(hits, cards, asOf, ms);
  }

  /**
   * 내 주문 목록(지시서 1011 §6.1 ORDER_LIST) — 본인 범위(OrderScope) + 상태·기간 조건(질문에서 바꾼 값), 최근 확정 순. 0건은 정상 빈
   * 목록(READY, 문서 검색으로 넘기지 않음). 검색 장애는 UNAVAILABLE.
   */
  private Result orderList(Asker who, String scope, QuestionIntent.OrderListQuery q) {
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    Map<String, Long> ms = new LinkedHashMap<>();
    if (filter.isEmpty()) {
      return new Result(
          Exit.ORDER,
          List.of(),
          NO_DECISION,
          null,
          0,
          ms,
          OrderAnswer.list(List.of(), q.label()),
          new Orders(OrderStatus.READY, List.of(), null));
    }
    List<Map<String, Object>> f = new java.util.ArrayList<>(filter.get());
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
      hits = orders.recent(props.orders().alias(), f, props.orders().size());
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 주문 목록 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      return new Result(
          Exit.ORDER,
          List.of(),
          NO_DECISION,
          null,
          0,
          ms,
          OrderAnswer.UNAVAILABLE,
          new Orders(OrderStatus.UNAVAILABLE, List.of(), null));
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    log.info(
        "RAG 검색 끝=ORDER_LIST scope={} 상태조건={} 기간조건={} 건수={} ms={}",
        scope,
        !q.statuses().isEmpty(),
        q.from() != null,
        hits.size(),
        ms);
    List<OrderCard> cards = hits.stream().map(RagSearch::card).toList();
    String asOf =
        hits.stream()
            .map(h -> h.path("indexedAt").asString(null))
            .filter(java.util.Objects::nonNull)
            .max(String::compareTo)
            .orElse(null);
    List<OrderAnswer.Item> items = hits.stream().map(RagSearch::item).toList();
    return new Result(
        Exit.ORDER,
        List.of(),
        NO_DECISION,
        null,
        0,
        ms,
        OrderAnswer.list(items, q.label()),
        new Orders(OrderStatus.READY, cards, asOf));
  }

  /**
   * 내 취소·반품·교환 진행(2026-12-01 지시서 1011 클레임 연결, CLAIM_STATUS). 범위는 {@link
   * com.pmart.hybridquery.domain.ClaimAnswer#scope} — 클레임을 보지 않는 주체면 null(문서 검색으로). 0건은 정상 빈 목록,
   * 장애는 UNAVAILABLE.
   */
  private @Nullable Result claimStatus(Asker who, String scope, @Nullable String orderNumber) {
    var filter =
        com.pmart.hybridquery.domain.ClaimAnswer.scope(who.customer(), who.subject(), who.roles());
    // 직원은 주문번호가 있을 때만(어느 고객 것인지 모른 채 섞인 최근 목록을 주지 않는다, 2026-12-01)
    if (filter.isEmpty() || orders == null || (!who.customer() && orderNumber == null)) {
      return null;
    }
    List<Map<String, Object>> f = new java.util.ArrayList<>(filter.get());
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
              Exit.ORDER,
              List.of(),
              NO_DECISION,
              null,
              0,
              ms,
              com.pmart.hybridquery.domain.ClaimAnswer.UNAVAILABLE)
          .withClaims(new Claims(OrderStatus.UNAVAILABLE, List.of(), null));
    }
    ms.put("claims", (System.nanoTime() - t0) / 1_000_000);
    List<com.pmart.hybridquery.domain.ClaimAnswer.Brief> items =
        hits.stream().map(RagSearch::claimBrief).toList();
    log.info("RAG 검색 끝=CLAIM_STATUS scope={} 건수={} ms={}", scope, items.size(), ms);
    return new Result(
            Exit.ORDER,
            List.of(),
            NO_DECISION,
            null,
            0,
            ms,
            com.pmart.hybridquery.domain.ClaimAnswer.answer(items))
        .withClaims(new Claims(OrderStatus.READY, items, latest(hits)));
  }

  /** 고른 주문의 클레임(같은 범위) — 못 읽으면 null(사실 묶음은 그대로). */
  private @Nullable List<com.pmart.hybridquery.domain.ClaimAnswer.Brief> claimsOfOrder(
      Asker who, String orderId) {
    var filter =
        com.pmart.hybridquery.domain.ClaimAnswer.scope(who.customer(), who.subject(), who.roles());
    if (filter.isEmpty() || orders == null) {
      return null;
    }
    try {
      List<Map<String, Object>> f = new java.util.ArrayList<>(filter.get());
      f.add(Map.of("term", Map.of("orderId", orderId)));
      return orders.claims(f, 10).stream().map(RagSearch::claimBrief).toList();
    } catch (RuntimeException e) {
      log.warn("RAG 고른 주문 클레임 조회 실패 — {}", e.getClass().getSimpleName());
      return null;
    }
  }

  private static @Nullable String latest(List<JsonNode> hits) {
    return hits.stream()
        .map(h -> h.path("indexedAt").asString(null))
        .filter(java.util.Objects::nonNull)
        .max(String::compareTo)
        .orElse(null);
  }

  static com.pmart.hybridquery.domain.ClaimAnswer.Brief claimBrief(JsonNode h) {
    String type = h.path("type").asString("");
    String state = h.path("state").asString("");
    String refund = h.path("refundState").asString(null);
    JsonNode lines = h.path("lines");
    String first = lines.path(0).path("productName").asString(null);
    String summary =
        first == null ? null : lines.size() > 1 ? first + " 외 " + (lines.size() - 1) + "건" : first;
    return new com.pmart.hybridquery.domain.ClaimAnswer.Brief(
        h.path("claimId").asString(""),
        h.path("claimSeq").isNumber() ? h.path("claimSeq").asInt() : null,
        h.path("orderNumber").asString(null),
        type,
        com.pmart.hybridquery.domain.ClaimAnswer.TYPES.getOrDefault(type, type),
        state,
        com.pmart.hybridquery.domain.ClaimAnswer.STATES.getOrDefault(state, "확인 중"),
        h.path("openedAt").asString(null),
        h.path("returnDeadlineAt").asString(null),
        refund,
        refund == null ? null : com.pmart.hybridquery.domain.ClaimAnswer.REFUNDS.get(refund),
        summary);
  }

  private static OrderAnswer.Item item(JsonNode h) {
    return new OrderAnswer.Item(
        h.path("orderNumber").asString(null),
        h.path("status").asString(""),
        h.path("lines").path(0).path("productName").asString(null),
        h.path("lines").size(),
        instant(h.path("arrivalWindow").path("start").asString(null)),
        instant(h.path("arrivalWindow").path("end").asString(null)));
  }

  private static Result orderAnswer(
      List<JsonNode> hits, List<OrderCard> cards, @Nullable String asOf, Map<String, Long> ms) {
    List<OrderAnswer.Item> items =
        hits.stream()
            .map(
                h ->
                    new OrderAnswer.Item(
                        h.path("orderNumber").asString(null),
                        h.path("status").asString(""),
                        h.path("lines").path(0).path("productName").asString(null),
                        h.path("lines").size(),
                        instant(h.path("arrivalWindow").path("start").asString(null)),
                        instant(h.path("arrivalWindow").path("end").asString(null))))
            .toList();
    return new Result(
        Exit.ORDER,
        List.of(),
        NO_DECISION,
        null,
        0,
        ms,
        OrderAnswer.answer(items),
        new Orders(OrderStatus.READY, cards, asOf));
  }

  /**
   * 고른 주문으로 묻기(BR-115 주문 건 문의, 2026-12-01 — 사용자 "주문건 문의도 너가 말한대로 해줘"). 범위는 지금처럼 토큰 주체 본인·숨기지 않은
   * 주문만(OrderScope) + 그 orderId 하나.
   *
   * <ul>
   *   <li>주문 질문("언제 와요?")이면 그 주문 하나로 주문 답(exit ORDER).
   *   <li>정책·방법 질문("취소하려면?")이면 문서 답 + 그 주문의 지금 상태(orders READY).
   *   <li>남의·숨긴·없는 주문은 오류 없이 문서 답 + orders NO_MATCH — 주문이 있는지 드러내지 않는다.
   *   <li>주문 검색 장애·꺼짐은 orders UNAVAILABLE(주문 질문이면 ORDER, 아니면 문서 답과 함께).
   * </ul>
   */
  public Result searchForOrder(Asker who, String question, String docQuery, String orderId) {
    String scope = who.customer() ? "CUSTOMER" : "OPERATOR";
    boolean orderQuestion =
        OrderQuestion.route(question, who.customer()).order()
            || OrderQuestion.aboutPickedOrder(question);
    Orders unavailable = new Orders(OrderStatus.UNAVAILABLE, List.of(), null);
    if (!props.ordersEnabled() || orders == null) {
      return search(scope, docQuery).withOrders(unavailable);
    }
    var filter = OrderScope.filter(who.customer(), who.subject(), who.roles(), who.centers());
    Orders none = new Orders(OrderStatus.NO_MATCH, List.of(), null);
    if (filter.isEmpty()) {
      return search(scope, docQuery).withOrders(none);
    }
    long t0 = System.nanoTime();
    Map<String, Long> ms = new LinkedHashMap<>();
    List<JsonNode> hits;
    try {
      List<Map<String, Object>> f = new java.util.ArrayList<>(filter.get());
      f.add(Map.of("term", Map.of("orderId", orderId)));
      hits = orders.recent(props.orders().alias(), f, 1);
    } catch (RuntimeException e) {
      ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
      log.warn("RAG 고른 주문 검색 실패 scope={} — {}", scope, e.getClass().getSimpleName());
      if (orderQuestion) {
        return new Result(
            Exit.ORDER, List.of(), NO_DECISION, null, 0, ms, OrderAnswer.UNAVAILABLE, unavailable);
      }
      return search(scope, docQuery).withOrders(unavailable);
    }
    ms.put("orders", (System.nanoTime() - t0) / 1_000_000);
    log.info("RAG 고른 주문 scope={} 주문질문={} 찾음={} ms={}", scope, orderQuestion, !hits.isEmpty(), ms);
    if (hits.isEmpty()) {
      return search(scope, docQuery).withOrders(none);
    }
    List<OrderCard> cards = hits.stream().map(RagSearch::card).toList();
    String asOf = hits.get(0).path("indexedAt").asString(null);
    if (orderQuestion) {
      return orderAnswer(hits, cards, asOf, ms);
    }
    // 정책·방법 질문: 문서 답 + 그 주문의 지금 상태 + 사실 묶음·확인 질문(가능 여부는 단정하지 않음 — 지시서 1011 §8.3)
    return search(scope, docQuery)
        .withOrders(new Orders(OrderStatus.READY, cards, asOf))
        .withOrderPolicy(
            com.pmart.hybridquery.domain.OrderPolicy.of(
                    question, hits.get(0), cards.get(0).productSummary(), java.time.Instant.now())
                .withClaims(claimsOfOrder(who, orderId)));
  }

  private static OrderCard card(JsonNode h) {
    JsonNode lines = h.path("lines");
    String first = lines.path(0).path("productName").asString(null);
    String summary =
        first == null ? null : lines.size() > 1 ? first + " 외 " + (lines.size() - 1) + "건" : first;
    return new OrderCard(
        h.path("orderId").asString(""),
        h.path("orderNumber").asString(null),
        h.path("status").asString(""),
        OrderAnswer.label(h.path("status").asString("")),
        summary,
        h.path("arrivalWindow").path("start").asString(null),
        h.path("arrivalWindow").path("end").asString(null),
        h.path("totalAmount").isNumber() ? h.path("totalAmount").asLong() : null,
        h.path("confirmedAt").asString(null));
  }

  private static java.time.@Nullable Instant instant(@Nullable String s) {
    try {
      return s == null ? null : java.time.Instant.parse(s);
    } catch (java.time.format.DateTimeParseException e) {
      return null;
    }
  }

  /**
   * @param scope OPERATOR 또는 CUSTOMER
   */
  public Result search(String scope, String question) {
    String alias = "OPERATOR".equals(scope) ? "rag-operator" : "rag-customer";
    Map<String, Long> ms = new LinkedHashMap<>();
    long t0 = System.nanoTime();
    List<SearchHit> raw = es.bm25(alias, question, props.candidates());
    List<SearchHit> ranked = boost(raw, scope);
    Decision d;
    if (raw.isEmpty()) {
      d = evaluator.decide(evaluator.features(raw, List.of(), List.of(), List.of(), List.of()));
    } else {
      SearchHit top = raw.get(0);
      d =
          evaluator.decide(
              evaluator.features(
                  raw,
                  es.analyze(alias, question),
                  es.analyze(alias, es.chunkText(alias, top.chunkId())),
                  es.analyze(alias, top.sectionPath()),
                  es.analyze(alias, top.heading())));
    }
    ms.put("es", (System.nanoTime() - t0) / 1_000_000);
    if (d.acceptAtEs()) {
      List<SearchHit> cards = top(ranked, props.cards());
      String esAnswer = null;
      // 직원만, 설정이 켜져 있으면 ES 에서 끝난 질문도 근거 카드로 답(생각 단계 끔 — 2026-11-30 사용자 "(다)")
      if ("OPERATOR".equals(scope) && generator != null && generator.atEsExit()) {
        long t2 = System.nanoTime();
        List<String> passages = new ArrayList<>();
        for (SearchHit h : cards) {
          passages.add(h.sectionPath() + "\n" + es.chunkText(alias, h.chunkId()));
        }
        esAnswer = generator.answer(question, passages, false).orElse(null);
        ms.put("generate", (System.nanoTime() - t2) / 1_000_000);
      }
      log.info("RAG 검색 끝=ES scope={} 판정={} 답={} ms={}", scope, d.reason(), esAnswer != null, ms);
      return new Result(Exit.ES, withContents(alias, cards), d, null, 0, ms, esAnswer);
    }
    long t1 = System.nanoTime();
    VectorClient.Result v = vectors.search(alias, question, 10);
    ms.put("vector", (System.nanoTime() - t1) / 1_000_000);
    ms.put("embed", v.embedMillis());
    Double cos1 = v.hits().isEmpty() ? null : v.hits().get(0).raw();
    if (cos1 == null || cos1 < props.noAnswerCosine()) {
      log.info("RAG 검색 끝=답변불가 scope={} 판정={} cos1={} ms={}", scope, d.reason(), cos1, ms);
      return new Result(Exit.NO_ANSWER, List.of(), d, cos1, 1, ms, null);
    }
    List<SearchHit> fused = rrf(top(ranked, 10), v.hits(), props.rrfK());
    List<SearchHit> evidence = top(fused, props.cards());
    String answer = null;
    // 직원만 — 고객은 틀린 안내가 민원이 되므로 근거만(2026-11-29 측정: 고객 18건 중 2건 틀림)
    if ("OPERATOR".equals(scope) && generator.enabled()) {
      long t2 = System.nanoTime();
      List<String> passages = new ArrayList<>();
      for (SearchHit h : evidence) {
        passages.add(h.sectionPath() + "\n" + es.chunkText(alias, h.chunkId()));
      }
      answer = generator.answer(question, passages).orElse(null);
      ms.put("generate", (System.nanoTime() - t2) / 1_000_000);
    }
    log.info(
        "RAG 검색 끝=HYBRID scope={} 판정={} cos1={} 답={} ms={}",
        scope,
        d.reason(),
        cos1,
        answer != null,
        ms);
    return new Result(Exit.HYBRID, withContents(alias, evidence), d, cos1, 1, ms, answer);
  }

  List<SearchHit> boost(List<SearchHit> raw, String scope) {
    List<SearchHit> out = new ArrayList<>();
    for (SearchHit h : raw) {
      double f =
          "OPERATOR".equals(scope) && "POLICY".equals(h.documentType()) ? props.policyBoost() : 1.0;
      out.add(h.withScore(h.raw() * f));
    }
    out.sort(Comparator.comparingDouble(SearchHit::score).reversed());
    return out;
  }

  /** RRF — 같은 chunkId 는 한 줄(먼저 본 목록의 정보). */
  static List<SearchHit> rrf(List<SearchHit> a, List<SearchHit> b, int k) {
    Map<String, Double> score = new LinkedHashMap<>();
    Map<String, SearchHit> info = new LinkedHashMap<>();
    for (List<SearchHit> list : List.of(a, b)) {
      for (int i = 0; i < Math.min(10, list.size()); i++) {
        SearchHit h = list.get(i);
        score.merge(h.chunkId(), 1.0 / (k + i + 1), Double::sum);
        info.putIfAbsent(h.chunkId(), h);
      }
    }
    List<SearchHit> out = new ArrayList<>();
    score.entrySet().stream()
        .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
        .forEach(e -> out.add(info.get(e.getKey()).withScore(e.getValue())));
    return out;
  }

  private static List<SearchHit> top(List<SearchHit> l, int n) {
    return List.copyOf(l.subList(0, Math.min(n, l.size())));
  }
}
