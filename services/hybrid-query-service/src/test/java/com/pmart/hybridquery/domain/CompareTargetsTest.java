package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 비교 대상 낱말(지시서 1011 §8.2). */
class CompareTargetsTest {

  @Test
  void splitsTargets() {
    assertThat(CompareTargets.of("신라면이랑 진라면 차이가 뭐예요?")).containsExactly("신라면", "진라면");
    assertThat(CompareTargets.of("서울우유와 매일우유 비교해줘")).containsExactly("서울우유", "매일우유");
    assertThat(CompareTargets.of("신라면 vs 진라면 매운맛")).containsExactly("신라면", "진라면 매운맛");
    assertThat(CompareTargets.of("국산콩 두부하고 부침 두부 뭐가 나아?")).containsExactly("국산콩 두부", "부침 두부");
    assertThat(CompareTargets.of("사과 배 비교"))
        .containsExactly("사과 배"); // "사과"의 과는 이음말 아님 — 하나로 남아 다시 묻게 된다
    assertThat(CompareTargets.of("두 상품 차이가 뭐예요?")).containsExactly("두 상품");
  }
}
