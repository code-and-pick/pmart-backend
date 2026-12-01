package com.pmart.hybridquery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pmart.hybridquery.domain.SearchHit;
import com.pmart.hybridquery.infrastructure.EsRag;
import com.pmart.hybridquery.infrastructure.VectorClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

class RagSearchTest {

  static SearchHit h(String id, String type, double s) {
    return new SearchHit(id, id + ".md", "", "", type, s, s);
  }

  @Test
  void rrfAddsBothListsAndKeepsOneRowPerChunk() {
    var a = List.of(h("x", null, 0), h("y", null, 0), h("z", null, 0));
    var b = List.of(h("y", null, 0), h("w", null, 0));
    var out = RagSearch.rrf(a, b, 60);
    // y: 1/62 + 1/61 이 가장 크다, 그다음 x(1/61), w(1/62), z(1/63)
    assertThat(out).extracting(SearchHit::chunkId).containsExactly("y", "x", "w", "z");
  }

  @Test
  void policyBoostReordersOnlyOperatorAndKeepsRaw() {
    var props =
        new RagQueryProperties(
            null, null, 1.5, 0, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null, null);
    var s = new RagSearch(null, null, props, null);
    var raw = List.of(h("app", "APP_GUIDE", 20), h("pol", "POLICY", 15));
    assertThat(s.boost(raw, "OPERATOR"))
        .extracting(SearchHit::chunkId)
        .containsExactly("pol", "app");
    assertThat(s.boost(raw, "OPERATOR").get(0).raw()).isEqualTo(15.0);
    assertThat(s.boost(raw, "CUSTOMER"))
        .extracting(SearchHit::chunkId)
        .containsExactly("app", "pol");
  }

  @Test
  void esAuthFailureIsAnErrorNotNoAnswer() {
    // 검색 ES 에 인증을 켠 뒤 권한·비밀번호가 틀리면 401/403 — "관련 문서를 찾지 못했습니다"(NO_ANSWER)로 바꾸지 않는다
    var props =
        new RagQueryProperties(
            null, null, 1.5, 20, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null, null);
    for (HttpStatus status : List.of(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)) {
      EsRag es = mock(EsRag.class);
      when(es.bm25(anyString(), anyString(), anyInt()))
          .thenThrow(HttpClientErrorException.create(status, "x", null, null, null));
      var s = new RagSearch(es, mock(VectorClient.class), props, null);
      assertThatThrownBy(() -> s.search("OPERATOR", "질문"))
          .isInstanceOf(HttpClientErrorException.class);
    }
  }

  @Test
  void orderIndexFailureIsUnavailableNotNoMatch() {
    // 주문 검색 색인 장애 — "주문 없음"(NO_MATCH)으로 바꾸지 않는다(단계 C 설계 §7)
    var props =
        new RagQueryProperties(
            null,
            null,
            1.5,
            20,
            0.7,
            0.1,
            3,
            0.58,
            60,
            Duration.ofSeconds(1),
            null,
            new RagQueryProperties.Orders(true, null, 0, null));
    var orders = mock(com.pmart.hybridquery.infrastructure.EsOrders.class);
    when(orders.search(
            anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.any(),
            anyString(),
            anyInt()))
        .thenThrow(HttpClientErrorException.create(HttpStatus.FORBIDDEN, "x", null, null, null));
    var s = new RagSearch(mock(EsRag.class), mock(VectorClient.class), props, null, orders);
    var r = s.searchFor(new RagSearch.Asker(true, "CUS-1", List.of(), List.of()), "내 주문 언제 와요?");
    assertThat(r.exit()).isEqualTo(RagSearch.Exit.ORDER);
    assertThat(r.orders().status()).isEqualTo(RagSearch.OrderStatus.UNAVAILABLE);
    assertThat(r.answer()).isEqualTo(com.pmart.hybridquery.domain.OrderAnswer.UNAVAILABLE);
    // 꺼져 있으면 주문을 찾지 않는다
    var off =
        new RagQueryProperties(
            null, null, 1.5, 20, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null, null);
    EsRag es = mock(EsRag.class);
    when(es.bm25(anyString(), anyString(), anyInt())).thenReturn(List.of());
    VectorClient v = mock(VectorClient.class);
    when(v.search(anyString(), anyString(), anyInt()))
        .thenReturn(new VectorClient.Result(List.of(), 1));
    var r2 =
        new RagSearch(es, v, off, null, orders)
            .searchFor(new RagSearch.Asker(true, "CUS-1", List.of(), List.of()), "내 주문 언제 와요?");
    assertThat(r2.exit()).isNotEqualTo(RagSearch.Exit.ORDER);
    assertThat(r2.orders()).isNull();
  }

  @Test
  void metricsRecordIntentExitAndStagesWithoutQuestionText() {
    // 관측(지시서 1011 §10.2): 질문 종류·끝난 곳·단계 시간·판정만 — 질문 원문은 태그에 넣지 않는다
    var props =
        new RagQueryProperties(
            null,
            null,
            1.5,
            20,
            0.7,
            0.1,
            3,
            0.58,
            60,
            Duration.ofSeconds(1),
            null,
            new RagQueryProperties.Orders(true, null, 0, null));
    var orders = mock(com.pmart.hybridquery.infrastructure.EsOrders.class);
    when(orders.search(
            anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.any(),
            anyString(),
            anyInt()))
        .thenThrow(HttpClientErrorException.create(HttpStatus.FORBIDDEN, "x", null, null, null));
    var s = new RagSearch(mock(EsRag.class), mock(VectorClient.class), props, null, orders);
    var m = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    s.setMeters(m);
    s.searchFor(new RagSearch.Asker(true, "CUS-1", List.of(), List.of()), "내 주문 언제 와요?");
    assertThat(
            m.get("pmart.rag.request")
                .tag("intent", "ORDER_STATUS")
                .tag("exit", "ORDER")
                .tag("scope", "CUSTOMER")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(m.get("pmart.rag.stage").tag("stage", "orders").timer().count()).isEqualTo(1);
    assertThat(
            m.get("pmart.rag.outcome")
                .tag("judgement", "ORDER")
                .tag("answered", "true")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(m.getMeters())
        .allSatisfy(
            meter ->
                assertThat(meter.getId().getTags()).noneMatch(t -> t.getValue().contains("주문 언제")));
  }

  @Test
  void judgementTagsAreFewFixedValues() {
    var ev = new com.pmart.hybridquery.domain.SearchConfidenceEvaluator(0.7, 0.1);
    var f =
        new com.pmart.hybridquery.domain.SearchConfidenceEvaluator.Features(0, 0, 0, 0, 0, 0, 0);
    assertThat(RagSearch.judgement(RagSearch.NO_DECISION)).isEqualTo("ORDER");
    assertThat(RagSearch.judgement(ev.decide(f))).isEqualTo("LOW_COVERAGE");
    assertThat(
            RagSearch.judgement(
                ev.decide(
                    new com.pmart.hybridquery.domain.SearchConfidenceEvaluator.Features(
                        1, 0, 0, 1, 0, 0, 0))))
        .isEqualTo("LOW_GAP");
    assertThat(
            RagSearch.judgement(
                ev.decide(
                    new com.pmart.hybridquery.domain.SearchConfidenceEvaluator.Features(
                        1, 1, 0.5, 1, 0, 0, 0))))
        .isEqualTo("ES_ACCEPT");
  }

  @Test
  void esExitAnswersForStaffWithoutThinkingButNotForCustomers() {
    // ES 에서 끝나는 질문(핵심어 모두 맞음·점수 차 큼) — 직원은 생각 단계 없이 답, 고객은 모델을 부르지 않음(2026-11-30 "(다)")
    var props =
        new RagQueryProperties(
            null, null, 1.5, 20, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null, null);
    EsRag es = mock(EsRag.class);
    when(es.bm25(anyString(), anyString(), anyInt()))
        .thenReturn(List.of(h("a", "POLICY", 10), h("b", "POLICY", 4)));
    when(es.analyze(anyString(), anyString())).thenReturn(List.of("로그인", "유지"));
    when(es.chunkText(anyString(), anyString())).thenReturn("로그인 유지 12시간");
    when(es.contents(anyString(), org.mockito.ArgumentMatchers.anyList()))
        .thenReturn(java.util.Map.of());
    var gen = mock(com.pmart.hybridquery.infrastructure.OllamaAnswer.class);
    when(gen.atEsExit()).thenReturn(true);
    when(gen.answer(
            anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.eq(false)))
        .thenReturn(java.util.Optional.of("최대 12시간 유지됩니다."));
    var s = new RagSearch(es, mock(VectorClient.class), props, gen);
    var staff = s.search("OPERATOR", "로그인 유지");
    assertThat(staff.exit()).isEqualTo(RagSearch.Exit.ES);
    assertThat(staff.answer()).isEqualTo("최대 12시간 유지됩니다.");
    org.mockito.Mockito.verify(gen)
        .answer(
            anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.eq(false));
    var customer = s.search("CUSTOMER", "로그인 유지");
    assertThat(customer.exit()).isEqualTo(RagSearch.Exit.ES);
    assertThat(customer.answer()).isNull();
    org.mockito.Mockito.verify(gen, org.mockito.Mockito.times(1))
        .answer(
            anyString(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.anyBoolean());
  }
}
