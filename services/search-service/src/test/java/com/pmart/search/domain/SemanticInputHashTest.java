package com.pmart.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 실제 임베딩 입력 해시·태그 조각 걸러내기(지시서 1011 §4.4). */
class SemanticInputHashTest {

  static final SemanticRules.Source S =
      new SemanticRules.Source("P", "국산콩 두부", List.of("신선", "두부"), "부드러운 두부", null);

  @Test
  void inputHashChangesWhenOnlyTagsChange() {
    String a = SemanticRules.inputHash(SemanticRules.embeddingText(S, List.of("찌개용")), "m1");
    String b = SemanticRules.inputHash(SemanticRules.embeddingText(S, List.of("부침용")), "m1");
    String c = SemanticRules.inputHash(SemanticRules.embeddingText(S, List.of("찌개용")), "m1");
    assertThat(a).isNotEqualTo(b).isEqualTo(c);
    // 원문 해시는 태그와 상관없다 — 그래서 입력 해시가 따로 필요하다
    assertThat(SemanticRules.hash(S, "m1", "t1")).isEqualTo(SemanticRules.hash(S, "m1", "t1"));
  }

  @Test
  void inputHashChangesWithModel() {
    String text = SemanticRules.embeddingText(S, List.of("찌개용"));
    assertThat(SemanticRules.inputHash(text, "m1"))
        .isNotEqualTo(SemanticRules.inputHash(text, "m2"));
  }

  @Test
  void modelFragmentsAreDropped() {
    var mapper = JsonMapper.builder().build();
    List<String> tags =
        SemanticRules.parseTags(
            "{\"tags\":[\"찌개용\",\"50:00\",\"오렌:\",\"60:00g\",\"부드러운 식감\"]}", "국산콩 두부", mapper);
    assertThat(tags).containsExactly("찌개용", "부드러운 식감");
  }
}
