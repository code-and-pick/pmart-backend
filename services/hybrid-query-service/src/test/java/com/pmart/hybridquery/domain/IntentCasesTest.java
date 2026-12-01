package com.pmart.hybridquery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 질문 종류 판별 평가 묶음(지시서 1011 §10.1, 2026-12-01). 정답 파일 {@code intent-cases.txt} — 판별 규칙을 바꿀 때마다 전부 맞아야
 * 한다.
 */
class IntentCasesTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

  static Stream<Arguments> cases() throws IOException {
    try (InputStream in = IntentCasesTest.class.getResourceAsStream("/intent-cases.txt")) {
      String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      return Arrays.stream(text.split("\\R"))
          .map(String::strip)
          .filter(l -> !l.isEmpty() && !l.startsWith("#"))
          .map(l -> l.split("\\|", 5))
          .map(p -> Arguments.of(p[4], p[0], p[1], p[2], p[3]))
          .toList()
          .stream();
    }
  }

  @ParameterizedTest(name = "[{1}{2}] {0} → {3}")
  @MethodSource("cases")
  void classifies(String question, String who, String picked, String intent, String number) {
    var c = QuestionIntent.classify(question, "C".equals(who), "Y".equals(picked), TODAY);
    assertThat(c.intent().name()).as(question).isEqualTo(intent);
    assertThat(c.orderNumber())
        .as(question + " 주문번호")
        .isEqualTo("-".equals(number) ? null : number);
  }
}
