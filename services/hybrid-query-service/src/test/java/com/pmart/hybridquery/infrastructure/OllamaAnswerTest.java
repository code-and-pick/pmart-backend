package com.pmart.hybridquery.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 생각 단계(generation.think, 2026-11-30) — 본문에 생각 글이 섞여 와도 답·검사에는 JSON 만 쓴다. */
class OllamaAnswerTest {

  @Test
  void thinkTextInContentIsStripped() {
    assertThat(OllamaAnswer.stripThink("<think>\n먼저 근거를 본다\n</think>\n{\"answer\":\"30분\"}"))
        .isEqualTo("{\"answer\":\"30분\"}");
    assertThat(OllamaAnswer.stripThink("{\"answer\":\"30분\"}")).isEqualTo("{\"answer\":\"30분\"}");
  }
}
