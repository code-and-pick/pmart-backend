package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 고객 FAQ 규칙(BR-115 ③) — 옛 customer-assistant 와 같은 분류·질문·ID. */
class FaqRulesTest {

  @Test
  void categoryFromFileName() {
    assertThat(FaqRules.category("customer/faq/02-cancel.md")).isEqualTo("cancel");
    assertThat(FaqRules.category("customer/faq/03-delivery-status.md"))
        .isEqualTo("delivery-status");
    assertThat(FaqRules.category("customer/faq/README")).isNull();
  }

  @Test
  void questionDropsStatusTagAndIdIsStable() {
    assertThat(FaqRules.question("주문을 취소하고 싶어요 [확정 정책]")).isEqualTo("주문을 취소하고 싶어요");
    assertThat(FaqRules.faqId("cancel", "주문을 취소하고 싶어요"))
        .isEqualTo(FaqRules.faqId("cancel", "주문을 취소하고 싶어요"))
        .matches("cancel-[0-9a-f]{10}");
  }

  @Test
  void searchIgnoresCaseAndBoldMarks() {
    assertThat(FaqRules.matches("봉투값", "질문", "**봉투값(100원)도 환불**돼요")).isTrue();
    assertThat(FaqRules.matches("  ", "질문", "답")).isTrue();
    assertThat(FaqRules.matches("없음", "질문", "답")).isFalse();
  }
}
