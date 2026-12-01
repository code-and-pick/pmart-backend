package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** 고객 주문 목록 규칙(지시서 1011 §7) — order-service listOrders 계약의 기간·검색어와 커서 묶음. */
class OrderListRulesTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

  @Test
  void periodFollowsListOrdersContract() {
    // 둘 다 없으면 최근 3개월(오늘 서울 날짜 3개월 전 0시부터, 끝 없음)
    var def = OrderListRules.period(null, null, TODAY);
    assertThat(def.from()).isEqualTo(Instant.parse("2026-08-31T15:00:00Z"));
    assertThat(def.to()).isNull();
    // 둘 다 포함 — to 는 다음 날 0시 전까지
    var both = OrderListRules.period(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY);
    assertThat(both.from()).isEqualTo(Instant.parse("2026-10-31T15:00:00Z"));
    assertThat(both.to()).isEqualTo(Instant.parse("2026-11-30T15:00:00Z"));
    // 하나만 → 그쪽만
    assertThat(OrderListRules.period(LocalDate.of(2026, 11, 1), null, TODAY).to()).isNull();
    assertThat(OrderListRules.period(null, LocalDate.of(2026, 11, 1), TODAY).from()).isNull();
    assertThatThrownBy(
            () ->
                OrderListRules.period(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 1), TODAY))
        .isInstanceOf(OrderListRules.InvalidRequest.class);
  }

  @Test
  void queryIsTrimmedAndBounded() {
    assertThat(OrderListRules.query("  라면 ")).isEqualTo("라면");
    assertThat(OrderListRules.query("   ")).isNull();
    assertThat(OrderListRules.query(null)).isNull();
    assertThatThrownBy(() -> OrderListRules.query("가".repeat(101)))
        .isInstanceOf(OrderListRules.InvalidRequest.class);
    // 와일드카드 글자는 글자 그대로
    assertThat(OrderListRules.wildcard("1+1*")).isEqualTo("*1+1\\**");
    assertThat(OrderListRules.wildcard("a?b\\")).isEqualTo("*a\\?b\\\\*");
  }

  @Test
  void cursorIsBoundToCustomerAndConditions() {
    String b = OrderListRules.binding("CUS-A", "COMPLETED", null, null, "라면", TODAY);
    var c = new OrderListRules.Cursor(1_764_000_000_000L, "ORD-1", b, TODAY);
    var back = OrderListRules.decode(OrderListRules.encode(c));
    assertThat(back).isEqualTo(c);
    assertThat(back.after()).containsExactly(1_764_000_000_000L, "ORD-1");
    // 다른 고객·조건·첫 쪽 날짜면 묶음이 다르다
    assertThat(OrderListRules.binding("CUS-B", "COMPLETED", null, null, "라면", TODAY))
        .isNotEqualTo(b);
    assertThat(OrderListRules.binding("CUS-A", null, null, null, "라면", TODAY)).isNotEqualTo(b);
    assertThat(OrderListRules.binding("CUS-A", "COMPLETED", null, null, "우유", TODAY))
        .isNotEqualTo(b);
    assertThat(OrderListRules.binding("CUS-A", "COMPLETED", null, null, "라면", TODAY.plusDays(1)))
        .isNotEqualTo(b);
    assertThatThrownBy(() -> OrderListRules.decode("깨진커서"))
        .isInstanceOf(OrderListRules.InvalidRequest.class);
    assertThatThrownBy(() -> OrderListRules.decode("YWJj"))
        .isInstanceOf(OrderListRules.InvalidRequest.class);
  }
}
