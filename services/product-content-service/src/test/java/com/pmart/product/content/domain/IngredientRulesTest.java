package com.pmart.product.content.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 원재료 순서 목록(2026-12-01 — LAN 상품 383개의 실제 줄 모양). */
class IngredientRulesTest {

  @Test
  void splitsOnTopLevelCommasKeepingSubIngredients() {
    var r =
        IngredientRules.of(
            List.of(
                "원산지: 국산",
                "원재료명 및 함량: 연육54.82%[중국산/어육, D-소비톨, 설탕], 밀가루(밀/미국산, 호주산), 당근(국내산), 정제소금 등"));
    assertThat(r)
        .containsExactly("연육54.82%[중국산/어육, D-소비톨, 설탕]", "밀가루(밀/미국산, 호주산)", "당근(국내산)", "정제소금");
  }

  @Test
  void peanutPositionIsVisible() {
    var r = IngredientRules.of(List.of("원재료명 및 함량: 땅콩(미국산) 90%, 설탕, 정제소금."));
    assertThat(r.get(0)).startsWith("땅콩");
    assertThat(r).hasSize(3);
  }

  @Test
  void noLineMeansEmptyNotGuessed() {
    assertThat(IngredientRules.of(List.of("원산지: 국산", "내용량: 100g"))).isEmpty();
    assertThat(IngredientRules.of(List.of("원재료명: 멥쌀 99.9%(국산), 쌀미강추출물")))
        .containsExactly("멥쌀 99.9%(국산)", "쌀미강추출물");
  }
}
