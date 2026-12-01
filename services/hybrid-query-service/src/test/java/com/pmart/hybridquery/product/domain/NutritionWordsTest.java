package com.pmart.hybridquery.product.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 검색어 영양 낱말(지시서 1011 §6.2). */
class NutritionWordsTest {

  @Test
  void wholeWordsBecomeNutritionFilter() {
    var p = NutritionWords.parse("저당 과자");
    assertThat(p.query()).isEqualTo("과자");
    assertThat(p.options()).containsExactly("저당");
    assertThat(NutritionWords.parse("고단백 저당 간식").options()).containsExactly("고단백", "저당");
    assertThat(NutritionWords.parse("저당").query()).isNull(); // 검색어 없이 필터만
    assertThat(NutritionWords.parse("저당도 사과").options()).isEmpty(); // 낱말 전체만
    assertThat(NutritionWords.parse("과자").options()).isEmpty();
  }
}
