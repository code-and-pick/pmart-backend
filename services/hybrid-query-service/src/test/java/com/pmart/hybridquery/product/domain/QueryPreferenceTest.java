package com.pmart.hybridquery.product.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 취향 낱말(지시서 1011 §8.1). */
class QueryPreferenceTest {

  @Test
  void stripsWholePreferenceWordsOnly() {
    assertThat(QueryPreference.strip("저렴한 라면").query()).isEqualTo("라면");
    assertThat(QueryPreference.strip("저렴한 라면").removed()).containsExactly("저렴한");
    assertThat(QueryPreference.strip("맛있는 매운 라면 추천").query()).isEqualTo("매운 라면");
    assertThat(QueryPreference.strip("싼타페 키링").query()).isEqualTo("싼타페 키링"); // 이름 조각은 그대로
    assertThat(QueryPreference.strip("저렴한").query()).isEqualTo("저렴한"); // 다 떼면 원래대로
    assertThat(QueryPreference.strip("라면").removed()).isEmpty();
    assertThat(QueryPreference.strip(null).query()).isNull();
  }
}
