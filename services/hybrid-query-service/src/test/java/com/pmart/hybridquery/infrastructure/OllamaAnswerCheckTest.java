package com.pmart.hybridquery.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 생성 답 검사(지시서 1011 §3.3) — 정상 1 + 부정 사례가 통과하지 않아야 한다. */
class OllamaAnswerCheckTest {

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final List<String> DOCS =
      List.of("반품 정책 > 기한\n받은 날부터 7일 안에 신청, 회수비 3,000원", "교환 정책\n교환은 14일 안에 한 번");
  static final List<String> PRODUCTS = List.of("상품 > 신라면\n신라면 950원", "상품 > 진라면\n진라면 1,900원");

  static String check(String q, String json, List<String> docs) {
    JsonNode out = JSON.readTree(json);
    return OllamaAnswer.check(q, out, docs);
  }

  @Test
  void groundedAnswerWithValidCitationPasses() {
    assertThat(
            check(
                "반품 기한?",
                "{\"grounded\":true,\"answer\":\"받은 날부터 7일 안에 신청하면 되고 회수비는 3,000원입니다.\",\"usedIds\":[\"D1\"]}",
                DOCS))
        .isNull();
  }

  @Test
  void groundedMustBeExplicitTrue() {
    assertThat(check("q", "{\"answer\":\"7일 안에\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("grounded_missing");
    assertThat(check("q", "{\"grounded\":null,\"answer\":\"7일 안에\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("grounded_missing");
    assertThat(
            check("q", "{\"grounded\":\"true\",\"answer\":\"7일 안에\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("grounded_missing");
    assertThat(check("q", "{\"grounded\":false,\"answer\":\"7일 안에\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("not_grounded");
  }

  @Test
  void answerAndCitationsMustBeUsable() {
    assertThat(check("q", "{\"grounded\":true,\"answer\":\"  \",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("empty_answer");
    assertThat(check("q", "{\"grounded\":true,\"answer\":\"7일\",\"usedIds\":[]}", DOCS))
        .isEqualTo("no_citation");
    assertThat(check("q", "{\"grounded\":true,\"answer\":\"7일\"}", DOCS)).isEqualTo("no_citation");
    // 넘겨주지 않은 근거 ID(D3)·형식 밖(X1)이 하나라도 있으면 탈락(전에는 모르는 ID 를 무시했다)
    assertThat(
            check("q", "{\"grounded\":true,\"answer\":\"7일\",\"usedIds\":[\"D1\",\"D3\"]}", DOCS))
        .isEqualTo("citation_out_of_range");
    assertThat(check("q", "{\"grounded\":true,\"answer\":\"7일\",\"usedIds\":[\"X1\"]}", DOCS))
        .isEqualTo("citation_out_of_range");
  }

  @Test
  void numbersMustComeFromCitedEvidenceWithSameUnit() {
    assertThat(
            check(
                "q", "{\"grounded\":true,\"answer\":\"30일 안에 신청하세요.\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("number_not_in_evidence");
    // 인용하지 않은 근거(D2 의 14일)의 수
    assertThat(
            check(
                "q", "{\"grounded\":true,\"answer\":\"14일 안에 신청하세요.\",\"usedIds\":[\"D1\"]}", DOCS))
        .isEqualTo("number_not_in_evidence");
    // 같은 수, 다른 단위(3,000원 → 3,000개)
    assertThat(
            check(
                "q",
                "{\"grounded\":true,\"answer\":\"회수비는 3,000개입니다. 7일 안에.\",\"usedIds\":[\"D1\"]}",
                DOCS))
        .isEqualTo("number_unit_mismatch");
  }

  @Test
  void priceSwapBetweenCitedProductsIsRejected() {
    assertThat(
            check(
                "가격?",
                "{\"grounded\":true,\"answer\":\"신라면은 950원, 진라면은 1,900원입니다.\",\"usedIds\":[\"D1\",\"D2\"]}",
                PRODUCTS))
        .as("정상 비교(한 문장에 두 상품)는 각 상품 낱말이 자기 근거에만 있지만 두 값이 섞여 있다 — 보수적으로 탈락할 수 있다")
        .isIn(null, "number_from_other_evidence");
    assertThat(
            check(
                "가격?",
                "{\"grounded\":true,\"answer\":\"신라면은 1,900원입니다.\",\"usedIds\":[\"D1\",\"D2\"]}",
                PRODUCTS))
        .isEqualTo("number_from_other_evidence");
  }

  @Test
  void questionRepeatIsRejected() {
    assertThat(
            check(
                "7일 안에 반품돼요?",
                "{\"grounded\":true,\"answer\":\"7일 안에 반품돼요?\",\"usedIds\":[\"D1\"]}",
                DOCS))
        .isEqualTo("repeats_question");
  }
}
