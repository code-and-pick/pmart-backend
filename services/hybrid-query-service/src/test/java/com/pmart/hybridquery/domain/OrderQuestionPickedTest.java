package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 주문을 고른 뒤 질문(주문 건 문의) — 주문 낱말 없이 상태·때만 있어도 주문 질문, 방법·정책이면 문서. */
class OrderQuestionPickedTest {

  @Test
  void stateWithoutHowIsAboutThePickedOrder() {
    assertThat(OrderQuestion.aboutPickedOrder("언제 와요?")).isTrue();
    assertThat(OrderQuestion.aboutPickedOrder("지금 어디쯤이에요")).isTrue();
    assertThat(OrderQuestion.aboutPickedOrder("취소하려면 어떻게 하나요?")).isFalse();
    assertThat(OrderQuestion.aboutPickedOrder("포장 상태 기준이 뭐예요")).isFalse();
    assertThat(OrderQuestion.aboutPickedOrder("환불 받을 수 있나")).isFalse();
  }
}
