package com.pmart.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 사람이 확정한 꼬리표(지시서 1011 §4.4) — 적용과 결정 지문(파이썬 대조 도구와 같은 글자). */
class TagDecisionsTest {

  static final String DOC =
      """
      {"version":"v1","decisions":[
        {"productId":"P1","tag":"탄산수","decision":"REMOVE"},
        {"productId":"P1","tag":"50:00","decision":"REMOVE"},
        {"productId":"P1","tag":"없음","decision":"REPLACE","replacement":"분리 안 됨"},
        {"productId":"P1","tag":"않음","decision":"REPLACE","replacement":"분리 안 됨"},
        {"productId":"P1","tag":"끓이기","decision":"KEEP"},
        {"productId":"P2","tag":"x","decision":"WHAT"}
      ]}
      """;

  @Test
  void humanDecisionsWin() {
    TagDecisions d = TagDecisions.from(JsonMapper.builder().build().readTree(DOC));
    assertThat(d.apply("P1", List.of("얼큰", "탄산수", "없음", "않음")))
        .containsExactly("얼큰", "분리 안 됨", "끓이기");
    assertThat(d.apply("P9", List.of("a"))).containsExactly("a"); // 결정 없는 상품 그대로
    assertThat(d.fingerprint("P9")).isEmpty();
    assertThat(d.fingerprint("P2")).isEmpty(); // 모르는 결정은 무시
    // product_audit.py load_tag_decisions 와 같은 글자(test_product_audit.py 에 같은 기대값)
    assertThat(d.fingerprint("P1")).isEqualTo("v1|r=[50:00, 탄산수]|p={않음=분리 안 됨, 없음=분리 안 됨}|k=[끓이기]");
  }

  @Test
  void realFileLoads() throws Exception {
    try (var in = getClass().getResourceAsStream("/semantic/tag-decisions.json")) {
      TagDecisions d = TagDecisions.from(JsonMapper.builder().build().readTree(in));
      assertThat(d.fingerprint("PRD-07cdd92d-54ec-42aa-937c-09ff40a00457")).contains("탄산수");
    }
  }
}
