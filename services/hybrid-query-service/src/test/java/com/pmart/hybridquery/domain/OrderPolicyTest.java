package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 주문+정책 사실 묶음(지시서 1011 §8.3) — 가능 여부를 단정하지 않는다. */
class OrderPolicyTest {

  static final JsonMapper M = JsonMapper.builder().build();
  static final Instant NOW = Instant.parse("2026-12-01T09:00:00Z");

  @Test
  void receivedOrderGetsFactsAndQuestionsNotAVerdict() {
    var o =
        M.readTree(
            "{\"orderId\":\"O1\",\"status\":\"COMPLETED\",\"completedAt\":\"2026-11-29T08:30:00Z\","
                + "\"indexedAt\":\"2026-11-29T08:31:00Z\"}");
    var r = OrderPolicy.of("이거 반품돼요?", o, "두부", NOW);
    assertThat(r.claimType()).isEqualTo(OrderPolicy.ClaimType.RETURN);
    assertThat(r.facts().hoursSinceCompleted()).isEqualTo(48L); // 사실 — 기한 판정 아님
    assertThat(r.facts().statusLabel()).isEqualTo("배송 완료");
    assertThat(r.questions()).hasSize(2);
    assertThat(r.note()).doesNotContain("가능합니다").contains("확정");
    assertThat(r.factsAsOf()).isEqualTo("2026-11-29T08:31:00Z");
  }

  @Test
  void notYetDeliveredAndCancelAndOther() {
    var moving = M.readTree("{\"orderId\":\"O2\",\"status\":\"IN_DELIVERY\"}");
    var r = OrderPolicy.of("교환하고 싶어요", moving, null, NOW);
    assertThat(r.claimType()).isEqualTo(OrderPolicy.ClaimType.EXCHANGE);
    assertThat(r.questions()).isEmpty();
    assertThat(r.note()).isEqualTo(OrderPolicy.NOTE_NOT_DELIVERED);
    assertThat(r.facts().hoursSinceCompleted()).isNull();
    assertThat(OrderPolicy.of("취소할래요", moving, null, NOW).note())
        .isEqualTo(OrderPolicy.NOTE_CANCEL);
    assertThat(OrderPolicy.of("영수증 어떻게 받아요", moving, null, NOW).claimType())
        .isEqualTo(OrderPolicy.ClaimType.OTHER);
    assertThat(OrderPolicy.claimType("환불 언제 돼요")).isEqualTo(OrderPolicy.ClaimType.REFUND);
  }
}
