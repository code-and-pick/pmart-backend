package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.hybridquery.domain.QuestionIntent.Intent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 질문 의도(지시서 1011 §6.1) — 지시서 예시 5개와 경계. 오늘 = 2026-12-01(서울). */
class QuestionIntentTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

  static QuestionIntent.Classified c(String q) {
    return QuestionIntent.classify(q, true, false, TODAY);
  }

  @Test
  void directiveExamples() {
    assertThat(c("내 주문 목록 보여줘").intent()).isEqualTo(Intent.ORDER_LIST);
    var cancelled = c("지난달 취소된 주문");
    assertThat(cancelled.intent()).isEqualTo(Intent.ORDER_LIST);
    assertThat(cancelled.listQuery().statuses()).containsExactly("CANCELLED");
    assertThat(cancelled.listQuery().from()).isEqualTo(Instant.parse("2026-10-31T15:00:00Z"));
    assertThat(cancelled.listQuery().to()).isEqualTo(Instant.parse("2026-11-30T15:00:00Z"));
    assertThat(cancelled.listQuery().label()).isEqualTo("지난달 · 취소");
    // 고른 주문: 상태 질문 / 방법·정책 질문
    assertThat(QuestionIntent.classify("이 주문 배송 언제 와요?", true, true, TODAY).intent())
        .isEqualTo(Intent.ORDER_STATUS);
    assertThat(QuestionIntent.classify("이 주문 반품 조건이 어떻게 돼요?", true, true, TODAY).intent())
        .isEqualTo(Intent.ORDER_WITH_POLICY);
    assertThat(c("두 상품 차이가 뭐예요?").intent()).isEqualTo(Intent.PRODUCT_COMPARE);
  }

  @Test
  void statusQuestionsAndPolicyStayAsBefore() {
    assertThat(c("주문한 거 언제 와요?").intent()).isEqualTo(Intent.ORDER_STATUS);
    assertThat(c("주문한 거 취소됐어?").intent()).as("상태 낱말만 — 목록 아님").isEqualTo(Intent.ORDER_STATUS);
    assertThat(c("어제 시킨 라면 언제 와요?").intent()).as("기간 낱말이 있어도 상태 질문").isEqualTo(Intent.ORDER_STATUS);
    assertThat(c("주문 취소는 어떻게 해요?").intent()).isEqualTo(Intent.POLICY_SEARCH);
    assertThat(c("반품 기간이 얼마나 돼요?").intent()).isEqualTo(Intent.POLICY_SEARCH);
    var numbered = c("12345678 주문 어디쯤이에요?");
    assertThat(numbered.intent()).isEqualTo(Intent.ORDER_STATUS);
    assertThat(numbered.orderNumber()).isEqualTo("12345678");
    assertThat(c("12345678 주문 반품 방법").intent()).isEqualTo(Intent.ORDER_WITH_POLICY);
  }

  @Test
  void staffNeverGetsOrderList() {
    assertThat(QuestionIntent.classify("내 주문 목록 보여줘", false, false, TODAY).intent())
        .isEqualTo(Intent.POLICY_SEARCH);
  }

  @Test
  void periodsAndStatuses() {
    var recent = c("최근 7일 주문 내역").listQuery();
    assertThat(recent.from()).isEqualTo(Instant.parse("2026-11-24T15:00:00Z"));
    assertThat(recent.to()).isEqualTo(Instant.parse("2026-12-01T15:00:00Z"));
    assertThat(recent.label()).isEqualTo("최근 7일");
    var month = c("이번 달 배송 완료된 주문 보여줘").listQuery();
    assertThat(month.statuses()).containsExactly("COMPLETED");
    assertThat(month.from()).isEqualTo(Instant.parse("2026-11-30T15:00:00Z"));
    assertThat(c("배송 중인 주문 목록").listQuery().statuses())
        .containsExactlyElementsOf(QuestionIntent.ACTIVE);
    assertThat(c("최근 3개월 주문 전체").listQuery().label()).isEqualTo("최근 3개월");
    // 모르는 기간 표현은 조건을 만들지 않는다
    var odd = c("작년 여름 주문 목록");
    assertThat(odd.intent()).isEqualTo(Intent.ORDER_LIST);
    assertThat(odd.listQuery().from()).isNull();
    assertThat(odd.listQuery().statuses()).isEqualTo(List.of());
    // 0·과한 값은 기간 없음
    assertThat(c("최근 0일 주문 목록").listQuery().from()).isNull();
  }

  @Test
  void listAnswerTexts() {
    assertThat(OrderAnswer.list(List.of(), "지난달 · 취소")).isEqualTo("지난달 · 취소 주문이 없어요.");
    assertThat(OrderAnswer.list(List.of(), "")).isEqualTo("주문이 없어요.");
  }

  @Test
  void claimProgressQuestions() {
    assertThat(c("반품 신청한 거 어떻게 됐어요?").intent()).isEqualTo(Intent.CLAIM_STATUS);
    assertThat(c("환불 언제 돼요?").intent()).isEqualTo(Intent.CLAIM_STATUS);
    assertThat(c("교환 진행 상황 알려줘").intent()).isEqualTo(Intent.CLAIM_STATUS);
    assertThat(c("반품은 어떻게 하나요?").intent()).isEqualTo(Intent.POLICY_SEARCH); // 방법
    assertThat(c("주문한 거 취소됐어?").intent()).isEqualTo(Intent.ORDER_STATUS); // 취소는 주문 상태 그대로
    assertThat(QuestionIntent.classify("반품 어떻게 됐어?", false, false, TODAY).intent())
        .as("직원은 주문번호 없이 클레임 진행 의도를 쓰지 않는다")
        .isNotEqualTo(Intent.CLAIM_STATUS);
    var staff = QuestionIntent.classify("22222222 환불 진행 상황 알려줘", false, false, TODAY);
    assertThat(staff.intent()).isEqualTo(Intent.CLAIM_STATUS);
    assertThat(staff.orderNumber()).isEqualTo("22222222");
    assertThat(QuestionIntent.classify("22222222 배송 어디쯤이야?", false, false, TODAY).intent())
        .isEqualTo(Intent.ORDER_STATUS);
  }
}
