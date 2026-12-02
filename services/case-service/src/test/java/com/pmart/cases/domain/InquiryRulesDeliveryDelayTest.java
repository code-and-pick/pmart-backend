package com.pmart.cases.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 배송 지연 신고(0.23.0 — 2026-11-18 사용자 "A해줘"): 주문이 확정 뒤 ~ 배송 완료 전일 때만. */
class InquiryRulesDeliveryDelayTest {

  @Test
  void delayIsAcceptedWhileOrderIsInProgress() {
    for (String s :
        new String[] {
          "CONFIRMED", "PREPARING", "PARTIALLY_HANDED_OVER", "IN_DELIVERY", "PARTIALLY_DELIVERED"
        }) {
      assertThat(InquiryRules.deliveryIssueAllowed("DELAYED", s)).as(s).isTrue();
    }
  }

  @Test
  void delayIsRejectedBeforeConfirmationAfterCompletionOrWhenStatusUnknown() {
    for (String s :
        new String[] {
          "COMPLETED", "CANCELLED", "EXPIRED", "DRAFT", "PAYMENT_PENDING", "PAYMENT_UNKNOWN", "X"
        }) {
      assertThat(InquiryRules.deliveryIssueAllowed("DELAYED", s)).as(s).isFalse();
    }
    assertThat(InquiryRules.deliveryIssueAllowed("DELAYED", null)).isFalse();
  }

  @Test
  void otherIssuesAndPlainInquiriesDoNotLookAtStatus() {
    assertThat(InquiryRules.deliveryIssueAllowed("NOT_RECEIVED", "COMPLETED")).isTrue();
    assertThat(InquiryRules.deliveryIssueAllowed(null, "CANCELLED")).isTrue();
  }

  /** 0.40.0(2026-12-02 사용자 "가+나로 진행"): 다른 곳에 옴은 배달이 끝난 뒤만, 받지 못함과 같은 오배송 흐름. */
  @Test
  void misdeliveredOnlyAfterDeliveryAndOpensMisdeliveryFlow() {
    assertThat(InquiryRules.deliveryIssueAllowed("MISDELIVERED", "COMPLETED")).isTrue();
    assertThat(InquiryRules.deliveryIssueAllowed("MISDELIVERED", "PARTIALLY_DELIVERED")).isTrue();
    for (String s : java.util.List.of("CONFIRMED", "PREPARING", "IN_DELIVERY", "CANCELLED")) {
      assertThat(InquiryRules.deliveryIssueAllowed("MISDELIVERED", s)).as(s).isFalse();
    }
    assertThat(InquiryRules.deliveryIssueAllowed("MISDELIVERED", null)).isFalse();
    assertThat(InquiryRules.opensMisdeliveryFlow("MISDELIVERED")).isTrue();
    assertThat(InquiryRules.opensMisdeliveryFlow("NOT_RECEIVED")).isTrue();
    assertThat(InquiryRules.opensMisdeliveryFlow("DELAYED")).isFalse();
  }
}
