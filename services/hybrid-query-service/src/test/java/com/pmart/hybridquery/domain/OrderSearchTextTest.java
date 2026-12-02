package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** 주문내역 검색창 문장 이해(2026-12-02 사용자 "문장 이해 검색") — 상태·기간·상품 낱말, 모르는 말은 상품 낱말로. */
class OrderSearchTextTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  @Test
  void statusPeriodAndProduct() {
    var p = OrderSearchText.parse("지난달 취소된 아이스크림", TODAY);
    assertThat(p.statuses()).containsExactly("CANCELLED");
    assertThat(p.from()).isEqualTo(LocalDate.of(2026, 11, 1).atStartOfDay(SEOUL).toInstant());
    assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 1).atStartOfDay(SEOUL).toInstant());
    assertThat(p.keyword()).isEqualTo("아이스크림");
    assertThat(p.label()).isEqualTo("지난달 · 취소 · 아이스크림");
  }

  @Test
  void fillersAndParticlesAreDropped() {
    var p = OrderSearchText.parse("최근 7일 동안 산 라면을 보여줘", TODAY);
    assertThat(p.statuses()).isEmpty();
    assertThat(p.from()).isEqualTo(LocalDate.of(2026, 11, 26).atStartOfDay(SEOUL).toInstant());
    assertThat(p.keyword()).isEqualTo("라면");
    var q = OrderSearchText.parse("배송 완료된 주문 내역", TODAY);
    assertThat(q.statuses()).containsExactly("COMPLETED");
    assertThat(q.keyword()).isNull();
    assertThat(q.label()).isEqualTo("배송 완료");
  }

  @Test
  void plainProductNameStaysAsIs() {
    var p = OrderSearchText.parse("매운 라면", TODAY);
    assertThat(p.statuses()).isEmpty();
    assertThat(p.from()).isNull();
    assertThat(p.keyword()).isEqualTo("매운 라면");
    assertThat(p.label()).isEqualTo("매운 라면");
  }
}
