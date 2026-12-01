package com.pmart.hybridquery.product.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 검색어 가격 조건(지시서 1011 §6.2). */
class PriceConditionTest {

  static void is(String q, String rest, Long min, Long max) {
    PriceCondition.Parsed p = PriceCondition.parse(q);
    assertThat(p.query()).as(q).isEqualTo(rest);
    assertThat(p.min()).as(q + " min").isEqualTo(min);
    assertThat(p.max()).as(q + " max").isEqualTo(max);
  }

  @Test
  void directiveExample() {
    PriceCondition.Parsed p = PriceCondition.parse("매운 라면 3천 원 이하");
    assertThat(p.query()).isEqualTo("매운 라면");
    assertThat(p.max()).isEqualTo(3000L);
    assertThat(p.min()).isNull();
    assertThat(p.text()).isEqualTo("3천 원 이하");
  }

  @Test
  void amounts() {
    is("두부 3000원 이하", "두부", null, 3000L);
    is("두부 3,000원 이하", "두부", null, 3000L);
    is("과자 1만원 이하", "과자", null, 10000L);
    is("과자 만원 이하", "과자", null, 10000L);
    is("한우 1만5천원 이상", "한우", 15000L, null);
    is("한우 2만 5천원 이상", "한우", 25000L, null);
    is("껌 5백원 이하", "껌", null, 500L);
    is("간식 1.5만원 이하", "간식", null, 15000L);
  }

  @Test
  void operators() {
    is("우유 3천원 미만", "우유", null, 2999L);
    is("우유 3천원 초과", "우유", 3001L, null);
    is("우유 3천원까지", "우유", null, 3000L);
    is("우유 3천원 넘는", "우유", 3000L, null);
    is("우유 3천원보다 싼", "우유", null, 3000L);
    is("과일 2천~5천원", "과일", 2000L, 5000L);
    is("과일 2000원에서 5000원 사이", "과일", 2000L, 5000L);
    is("선물세트 만원대", "선물세트", 10000L, 19999L);
    is("선물세트 3만원대", "선물세트", 30000L, 39999L);
    is("3천원 이하 라면", "라면", null, 3000L);
    is("3천원 이하", null, null, 3000L); // 가격만 — 검색어 없이 가격 범위
  }

  @Test
  void preferencesAndUnknownsMakeNoCondition() {
    is("저렴한 라면", "저렴한 라면", null, null); // 취향은 강제 조건이 아님
    is("가능하면 싼 우유", "가능하면 싼 우유", null, null);
    is("라면 5입", "라면 5입", null, null); // 원 없는 숫자는 가격이 아님
    is("우유 500ml", "우유 500ml", null, null);
    is("과일 5천~2천원", "과일 5천~2천원", null, null); // 뒤집힌 범위 — 조건 만들지 않음
    is("라면 0원 이하", "라면 0원 이하", null, null);
    is(null, null, null, null);
  }
}
