package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 주문 질문 가르기·범위·답 문장(ADR-0103 E-1). */
class OrderQuestionTest {

  @ParameterizedTest
  @ValueSource(
      strings = {"내 주문 언제 와요?", "어제 시킨 라면 어디쯤 왔어?", "주문한 거 배송 상태 알려줘", "배달 아직 안 와요", "제 주문 취소됐나요?"})
  void customerOrderStatusQuestionsGoToOrders(String q) {
    var r = OrderQuestion.route(q, true);
    assertThat(r.order()).as(q).isTrue();
    assertThat(r.orderNumber()).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "주문 취소는 어떻게 하나요?",
        "배송비 얼마예요?",
        "반품 수수료가 있나요?",
        "로그인은 최대 몇 시간까지 유지되나요?",
        "배달 가능한 지역이 어디예요?"
      })
  void policyAndHowToQuestionsStayWithDocuments(String q) {
    assertThat(OrderQuestion.route(q, true).order()).as(q).isFalse();
  }

  @Test
  void orderNumberRoutesForCustomerAndStaffButStaffNeedsANumber() {
    assertThat(OrderQuestion.route("12345678 주문 어떻게 됐어?", false).orderNumber())
        .isEqualTo("12345678");
    assertThat(OrderQuestion.route("주문번호 87654321", true).orderNumber()).isEqualTo("87654321");
    // 직원은 번호 없이는 문서로
    assertThat(OrderQuestion.route("강남 센터 주문 언제 와?", false).order()).isFalse();
    // 8자리가 아닌 숫자·0 으로 시작하는 숫자는 번호가 아니다
    assertThat(OrderQuestion.route("010-1234-5678 로 연락 주세요", false).order()).isFalse();
    assertThat(OrderQuestion.route("123456789 번", false).order()).isFalse();
  }

  @Test
  void scopeComesOnlyFromTokenRoles() {
    assertThat(OrderScope.filter(true, "CUS-1", List.of(), List.of()).orElseThrow())
        .containsExactly(
            Map.of("term", Map.of("access.customerId", "CUS-1")),
            Map.of("term", Map.of("visibility", "VISIBLE")));
    assertThat(OrderScope.filter(false, "op", List.of("CS_AGENT"), List.of()).orElseThrow())
        .isEmpty();
    assertThat(
            OrderScope.filter(false, "op", List.of("MFC_WORKER"), List.of("MFC-BJG-01"))
                .orElseThrow())
        .containsExactly(Map.of("terms", Map.of("access.centerIds", List.of("MFC-BJG-01"))));
    assertThat(OrderScope.filter(false, "op", List.of("MFC_SUPERVISOR"), List.of())).isEmpty();
    assertThat(OrderScope.filter(false, "op", List.of("MD", "RIDER_OPS"), List.of("MFC-1")))
        .isEmpty();
    assertThat(OrderScope.filter(true, "", List.of(), List.of())).isEmpty();
  }

  @Test
  void answerUsesAppStatusWordsAndSeoulTime() {
    var open =
        new OrderAnswer.Item(
            "12345678",
            "IN_DELIVERY",
            "매운 라면",
            2,
            Instant.parse("2026-11-30T04:00:00Z"),
            Instant.parse("2026-11-30T05:00:00Z"));
    assertThat(OrderAnswer.line(open))
        .isEqualTo("주문번호 12345678(매운 라면 외 1건): 배송 중. 도착 예정 11월 30일 13:00~14:00.");
    var done = new OrderAnswer.Item("87654321", "COMPLETED", "두부", 1, null, null);
    assertThat(OrderAnswer.line(done)).isEqualTo("주문번호 87654321(두부): 배송 완료.");
    var midnight =
        new OrderAnswer.Item(
            "1",
            "CONFIRMED",
            null,
            0,
            Instant.parse("2026-11-30T14:00:00Z"),
            Instant.parse("2026-11-30T15:00:00Z"));
    assertThat(OrderAnswer.line(midnight)).endsWith("도착 예정 11월 30일 23:00~24:00.");
    // 2026-12-02 사용자 "(가)로": "언제 도착해요?"에 상태만 답하던 것 — 끝난 주문은 완료 시각, 시간대 없는 주문은 아직 없음
    var delivered =
        new OrderAnswer.Item(
            "87654321", "COMPLETED", "두부", 1, null, null, Instant.parse("2026-12-01T05:05:00Z"));
    assertThat(OrderAnswer.line(delivered)).isEqualTo("주문번호 87654321(두부): 배송 완료. 12월 1일 14:05 도착.");
    var noWindow = new OrderAnswer.Item("2", "PREPARING", "두부", 1, null, null);
    assertThat(OrderAnswer.line(noWindow))
        .isEqualTo("주문번호 2(두부): 상품 준비 중. 도착 예정 시간은 아직 정해지지 않았어요.");
    var cancelled = new OrderAnswer.Item("3", "CANCELLED", "두부", 1, null, null);
    assertThat(OrderAnswer.line(cancelled)).isEqualTo("주문번호 3(두부): 주문 취소.");
    assertThat(OrderAnswer.answer(List.of(open, done))).endsWith("최근 주문 2건을 함께 보여 드려요.");
    assertThat(OrderAnswer.answer(List.of())).isEqualTo(OrderAnswer.NO_MATCH);
    assertThat(OrderAnswer.label("PARTIALLY_HANDED_OVER")).isEqualTo("배송 준비");
  }
}
