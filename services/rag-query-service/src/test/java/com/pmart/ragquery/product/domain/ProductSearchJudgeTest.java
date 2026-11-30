package com.pmart.ragquery.product.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 상품 충분성 판정(지시서 §6.2 · §10.1 시나리오). */
class ProductSearchJudgeTest {

  static ProductSearchJudge.Verdict judge(String q, String... names) {
    return ProductSearchJudge.judge(q, List.of(names), 5, 0.6);
  }

  @Test
  void exactProductNameIsEnough() {
    var v = judge("햇반 발아현미밥", "햇반 발아현미밥 210g");
    assertThat(v.sufficient()).isTrue();
    assertThat(v.reason()).isEqualTo(ProductSearchJudge.Reason.NAME_MATCH);
    // 맞는 비율의 경계는 설정값(평가셋으로 정함) — 2개 중 1개 = 0.5
    var two = List.of("햇반 발아현미밥 210g", "햇반 백미 210g");
    assertThat(ProductSearchJudge.judge("햇반 발아현미밥", two, 5, 0.6).sufficient()).isFalse();
    assertThat(ProductSearchJudge.judge("햇반 발아현미밥", two, 5, 0.5).sufficient()).isTrue();
  }

  @Test
  void onlyTheProductTypeMatchingIsNotEnough() {
    // "매운 라면" 에서 "라면"만 맞는 결과 — 충분하다고 하지 않는다
    var v = judge("매운 라면", "진라면 순한맛", "안성탕면", "매운 라면 볶음");
    assertThat(v.sufficient()).isFalse();
    assertThat(v.reason()).isEqualTo(ProductSearchJudge.Reason.TOP1_PARTIAL);
  }

  @Test
  void manyFittingResultsWithCloseScoresAreEnough() {
    // 점수 차는 보지 않는다 — 상위가 모두 맞으면 충분
    assertThat(judge("두부", "국산콩 두부", "부침 두부", "찌개 두부", "연두부", "순두부").sufficient()).isTrue();
  }

  @Test
  void manyResultsButFewFitAreNotEnough() {
    var v = judge("제로 콜라", "코카콜라 제로", "콜라맛 젤리", "콜라 캔디", "사이다", "환타");
    assertThat(v.sufficient()).isFalse();
    assertThat(v.reason()).isEqualTo(ProductSearchJudge.Reason.LOW_RATIO);
  }

  @Test
  void spacingAndCaseAreIgnored() {
    assertThat(judge("제로콜라", "코카 콜라 제로", "제로 콜라 500ml").reason())
        .isEqualTo(ProductSearchJudge.Reason.TOP1_PARTIAL); // 낱말 순서가 다르면 맞음이 아니다
    assertThat(judge("콜라 제로", "코카콜라 제로 500ML").sufficient()).isTrue();
  }

  @Test
  void noResultsIsNotEnough() {
    assertThat(judge("혼술 안주").reason()).isEqualTo(ProductSearchJudge.Reason.NO_RESULTS);
  }
}
