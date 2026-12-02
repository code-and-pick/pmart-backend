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

  /** BR-117: 상담 근거의 faqId = FAQ 상세(FaqCatalog)와 같은 ID, FAQ 가 아니면 null. */
  @Test
  void searchHitCarriesFaqIdOnlyForFaqChunks() {
    String id = FaqRules.faqId("cancel", "주문을 취소하고 싶어요");
    var faq =
        new SearchHit(
            "c1", "customer/faq/02-cancel.md", "취소 > 질문", "주문을 취소하고 싶어요 [확정 정책]", "FAQ", 1, 1);
    assertThat(faq.faqId()).isEqualTo(id);
    var vector =
        new SearchHit("c1", "customer/faq/02-cancel.md", "취소 > 질문", "주문을 취소하고 싶어요", null, 1, 1);
    assertThat(vector.faqId()).isEqualTo(id);
    var policy = new SearchHit("c2", "customer/policy/01-cancel.md", "취소", "주문 취소", "POLICY", 1, 1);
    assertThat(policy.faqId()).isNull();
    assertThat(
            new SearchHit("c3", "customer/policy/01-cancel.md", "취소", "주문 취소", null, 1, 1).faqId())
        .isNull();
  }

  @Test
  void searchIgnoresCaseAndBoldMarks() {
    assertThat(FaqRules.matches("봉투값", "질문", "**봉투값(100원)도 환불**돼요")).isTrue();
    assertThat(FaqRules.matches("  ", "질문", "답")).isTrue();
    assertThat(FaqRules.matches("없음", "질문", "답")).isFalse();
  }
}
