package com.pmart.search.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.pmart.search.infrastructure.CategoryTreeClient;
import com.pmart.search.infrastructure.OllamaClient;
import com.pmart.search.infrastructure.SearchIndex;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검색 ES 인증·권한 실패(401·403) 때 상품 뒤 작업이 "벡터 없는 상품 0개"로 읽고 넘어가거나 무언가를 쓰지 않는다 — 예외로 멈추고(주기 실행은 경고만 남기고
 * 다음 차례에), ES 갱신·Ollama 호출이 없다(2026-11-30 사용자 지시).
 */
class SemanticEnricherAccessFailureTest {

  @Test
  void authFailureStopsTheCycleWithoutWriting() {
    SemanticProperties props =
        new SemanticProperties(
            true,
            "http://ollama",
            "embed",
            "tag",
            null,
            0.5,
            2.0,
            10,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            null,
            2,
            null,
            null,
            null);
    for (HttpStatus status : List.of(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)) {
      SearchIndex index = mock(SearchIndex.class);
      OllamaClient ollama = mock(OllamaClient.class);
      when(index.search(anyString(), any()))
          .thenThrow(HttpClientErrorException.create(status, "x", null, null, null));
      SemanticEnricher enricher =
          new SemanticEnricher(
              props,
              index,
              ollama,
              mock(CategoryTreeClient.class),
              JsonMapper.builder().build(),
              Clock.systemUTC());

      assertThatThrownBy(enricher::runOnce).isInstanceOf(HttpClientErrorException.class);
      verify(index, never()).update(anyString(), anyString(), any());
      verifyNoInteractions(ollama);
    }
  }
}
