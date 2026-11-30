package com.pmart.ragquery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pmart.ragquery.domain.SearchHit;
import com.pmart.ragquery.infrastructure.EsRag;
import com.pmart.ragquery.infrastructure.VectorClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

class RagSearchTest {

  static SearchHit h(String id, String type, double s) {
    return new SearchHit(id, id + ".md", "", "", type, s, s);
  }

  @Test
  void rrfAddsBothListsAndKeepsOneRowPerChunk() {
    var a = List.of(h("x", null, 0), h("y", null, 0), h("z", null, 0));
    var b = List.of(h("y", null, 0), h("w", null, 0));
    var out = RagSearch.rrf(a, b, 60);
    // y: 1/62 + 1/61 이 가장 크다, 그다음 x(1/61), w(1/62), z(1/63)
    assertThat(out).extracting(SearchHit::chunkId).containsExactly("y", "x", "w", "z");
  }

  @Test
  void policyBoostReordersOnlyOperatorAndKeepsRaw() {
    var props =
        new RagQueryProperties(
            null, null, 1.5, 0, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null);
    var s = new RagSearch(null, null, props, null);
    var raw = List.of(h("app", "APP_GUIDE", 20), h("pol", "POLICY", 15));
    assertThat(s.boost(raw, "OPERATOR"))
        .extracting(SearchHit::chunkId)
        .containsExactly("pol", "app");
    assertThat(s.boost(raw, "OPERATOR").get(0).raw()).isEqualTo(15.0);
    assertThat(s.boost(raw, "CUSTOMER"))
        .extracting(SearchHit::chunkId)
        .containsExactly("app", "pol");
  }

  @Test
  void esAuthFailureIsAnErrorNotNoAnswer() {
    // 검색 ES 에 인증을 켠 뒤 권한·비밀번호가 틀리면 401/403 — "관련 문서를 찾지 못했습니다"(NO_ANSWER)로 바꾸지 않는다
    var props =
        new RagQueryProperties(
            null, null, 1.5, 20, 0.7, 0.1, 3, 0.58, 60, Duration.ofSeconds(1), null);
    for (HttpStatus status : List.of(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)) {
      EsRag es = mock(EsRag.class);
      when(es.bm25(anyString(), anyString(), anyInt()))
          .thenThrow(HttpClientErrorException.create(status, "x", null, null, null));
      var s = new RagSearch(es, mock(VectorClient.class), props, null);
      assertThatThrownBy(() -> s.search("OPERATOR", "질문"))
          .isInstanceOf(HttpClientErrorException.class);
    }
  }
}
