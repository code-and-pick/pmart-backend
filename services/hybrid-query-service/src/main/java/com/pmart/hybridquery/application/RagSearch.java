package com.pmart.hybridquery.application;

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
  // 주문·클레임 질문 처리(2026-12-01 RagSearch 에서 나눔 — 동작 그대로). 주문 질문이 꺼져 있으면 null
  private final @Nullable OrderQuestions orderQuestions;
  private final @Nullable ClaimQuestions claimQuestions;
  private @Nullable ProductCompare compare;

  private io.micrometer.core.instrument.@Nullable MeterRegistry meters;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void setCompare(@Nullable ProductCompare compare) {
    this.compare = compare;
  }

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void setMeters(io.micrometer.core.instrument.@Nullable MeterRegistry meters) {
    this.meters = meters;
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
    if (orders != null && props.ordersEnabled()) {
      this.claimQuestions = new ClaimQuestions(orders);
      this.orderQuestions =
          new OrderQuestions(orders, props.orders().alias(), props.orders().size(), claimQuestions);
    } else {
      this.claimQuestions = null;
      this.orderQuestions = null;
    }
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

  /**
   * 이어 묻기(BR-115 ①, 2026-12-01): 주문 질문 판별·주문 검색은 지금 질문(question)으로, 문서 검색은 앞 질문을 붙인 docQuery 로.
   *
   * <p>나눠 보내기만 한다(2026-12-01 정리): 질문 종류는 {@link QuestionIntent} 한 번, 처리는 종류별 — 상품 비교 {@link
   * ProductCompare}, 주문 목록·상태 {@link OrderQuestions}, 클레임 진행 {@link ClaimQuestions}, 그 밖은 문서 검색.
   */
  public Result searchFor(Asker who, String question, String docQuery) {
    long t0 = System.nanoTime();
    String scope = who.customer() ? "CUSTOMER" : "OPERATOR";
    QuestionIntent.Classified intent =
        QuestionIntent.classify(
            question, who.customer(), false, java.time.LocalDate.now(QuestionIntent.SEOUL_ZONE));
    return observed(
        intent.intent().name(), scope, t0, route(who, question, docQuery, scope, intent));
  }

  private Result route(
      Asker who, String question, String docQuery, String scope, QuestionIntent.Classified intent) {
    if (compare != null && intent.intent() == QuestionIntent.Intent.PRODUCT_COMPARE) {
      return search(scope, docQuery).withComparison(compare.compare(question));
    }
    if (orderQuestions == null || claimQuestions == null) {
      return search(scope, docQuery);
    }
    if (intent.intent() == QuestionIntent.Intent.ORDER_LIST) {
      return orderQuestions.list(who, scope, intent.listQuery());
    }
    if (intent.intent() == QuestionIntent.Intent.CLAIM_STATUS) {
      Result r = claimQuestions.status(who, scope, intent.orderNumber());
      if (r != null) {
        return r;
      }
    }
    OrderQuestion.Route route = OrderQuestion.route(question, who.customer());
    if (!route.order()) {
      return search(scope, docQuery);
    }
    return orderQuestions.byQuestion(who, scope, question, route, () -> search(scope, docQuery));
  }

  /**
   * 고른 주문으로 묻기(BR-115 주문 건 문의) — {@link OrderQuestions#picked}. 주문 질문이 꺼져 있으면 문서 답 + orders
   * UNAVAILABLE.
   */
  public Result searchForOrder(Asker who, String question, String docQuery, String orderId) {
    long t0 = System.nanoTime();
    String scope = who.customer() ? "CUSTOMER" : "OPERATOR";
    if (orderQuestions == null) {
      return observed(
          PICKED_ORDER,
          scope,
          t0,
          search(scope, docQuery).withOrders(OrderQuestions.unavailable()));
    }
    return observed(
        PICKED_ORDER,
        scope,
        t0,
        orderQuestions.picked(who, scope, question, orderId, () -> search(scope, docQuery)));
  }

  /** 고른 주문으로 물은 질문의 지표 intent 값(질문 종류 판별을 거치지 않는다). */
  static final String PICKED_ORDER = "PICKED_ORDER";

  /**
   * 관측(지시서 1011 §10.2, 2026-12-01): 질문 원문·사용자 없이 종류·끝난 곳·판정만 지표로.
   *
   * <ul>
   *   <li>{@code pmart.rag.request{intent,exit,scope}} — 전체 응답 시간(히스토그램 — p95 용)
   *   <li>{@code pmart.rag.stage{stage}} — 단계별 시간(es·vector·embed·generate·orders·claims).
   *       embed·generate 는 Ollama 를 쓰는 단계라 몰림(같은 Ollama 를 상품 벡터·꼬리표 작업과 같이 씀)을 여기서 본다
   *   <li>{@code pmart.rag.outcome{exit,judgement,answered}} — 판정(ES 통과·coverage 부족·relGap 부족·주문)과
   *       생성 답이 나왔는지
   * </ul>
   */
  private Result observed(String intent, String scope, long t0, Result r) {
    io.micrometer.core.instrument.MeterRegistry m = meters;
    if (m == null) {
      return r;
    }
    try {
      io.micrometer.core.instrument.Timer.builder("pmart.rag.request")
          .description("문서·주문 질문 응답 시간(질문 종류·끝난 곳별)")
          .tag("intent", intent)
          .tag("exit", r.exit().name())
          .tag("scope", scope)
          .publishPercentileHistogram()
          .register(m)
          .record(System.nanoTime() - t0, java.util.concurrent.TimeUnit.NANOSECONDS);
      for (Map.Entry<String, Long> e : r.millis().entrySet()) {
        if (e.getValue() == null || e.getValue() < 0) {
          continue;
        }
        io.micrometer.core.instrument.Timer.builder("pmart.rag.stage")
            .description("문서·주문 질문 단계별 시간(embed·generate = Ollama)")
            .tag("stage", e.getKey())
            .publishPercentileHistogram()
            .register(m)
            .record(e.getValue(), java.util.concurrent.TimeUnit.MILLISECONDS);
      }
      io.micrometer.core.instrument.Counter.builder("pmart.rag.outcome")
          .description("문서·주문 질문 판정과 생성 답 여부")
          .tag("exit", r.exit().name())
          .tag("judgement", judgement(r.decision()))
          .tag("answered", String.valueOf(r.answer() != null))
          .register(m)
          .increment();
    } catch (RuntimeException e) {
      log.warn("RAG 지표 기록 실패 — {}", e.getClass().getSimpleName());
    }
    return r;
  }

  /** 판정 이유(숫자가 든 글)를 지표용 몇 가지 값으로. */
  static String judgement(Decision d) {
    if (d == NO_DECISION || "ORDER".equals(d.reason())) {
      return "ORDER";
    }
    if (d.acceptAtEs()) {
      return "ES_ACCEPT";
    }
    return d.reason().startsWith("coverage") ? "LOW_COVERAGE" : "LOW_GAP";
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
