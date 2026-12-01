package com.pmart.hybridquery.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 이어 묻기 검색 문장·자르기(BR-115 ①). */
class ChatHistoryTest {

  @Test
  void followUpUsesOnlyTheLastPreviousQuestion() {
    assertThat(ChatHistory.followUpQuery("그건 언제 돼요?", null)).isEqualTo("그건 언제 돼요?");
    assertThat(ChatHistory.followUpQuery("그건 언제 돼요?", List.of())).isEqualTo("그건 언제 돼요?");
    assertThat(ChatHistory.followUpQuery("그건 언제 돼요?", List.of("배송비 얼마예요?", "  반품 하고 싶어요 ")))
        .isEqualTo("반품 하고 싶어요 그건 언제 돼요?");
  }

  @Test
  void clipKeepsShortTextAndCutsLongText() {
    assertThat(ChatHistory.clip(null, 5)).isNull();
    assertThat(ChatHistory.clip(" 짧은 글 ", 10)).isEqualTo("짧은 글");
    assertThat(ChatHistory.clip("가나다라마바사", 3)).isEqualTo("가나다");
  }
}
