package com.pmart.embedding.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pmart.embedding.application.DocumentEmbedding;
import com.pmart.embedding.application.EmbeddingProperties;
import com.pmart.embedding.application.EmbeddingQueue;
import com.pmart.embedding.application.Reconciler;
import com.pmart.embedding.domain.DocumentState;
import com.pmart.embedding.domain.Scope;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * ES 인증·권한·연결 실패(검색 ES 에 인증·TLS 를 켤 때 생길 수 있는 오류)를 <b>빈 말뭉치·문서 내림으로 읽지 않는다</b> — 벡터를 내리지 않고, 맞춰 보기는
 * 일을 넣지 않는다(2026-11-30 사용자 지시 "인증·TLS 오류를 빈 데이터나 삭제로 해석해 벡터를 내리지 않는지도 시험"). 색인이 없을 때(404)는 맞춰 보기가 그
 * 범위를 건너뛰고, 문서 하나 맞추기는 예외로 멈춘다.
 */
class EsAccessFailureTest {

  HttpServer es;

  @AfterEach
  void stop() {
    if (es != null) {
      es.stop(0);
    }
  }

  /** 모든 요청에 같은 상태 코드로 답하는 가짜 ES. */
  String esAnswering(int status) throws Exception {
    es = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    es.createContext(
        "/",
        ex -> {
          ex.getRequestBody().readAllBytes();
          byte[] out = "{\"error\":\"x\"}".getBytes(StandardCharsets.UTF_8);
          ex.getResponseHeaders().add("Content-Type", "application/json");
          ex.sendResponseHeaders(status, out.length);
          ex.getResponseBody().write(out);
          ex.close();
        });
    es.start();
    return "http://127.0.0.1:" + es.getAddress().getPort();
  }

  static String closedPort() throws Exception {
    try (ServerSocket s = new ServerSocket(0)) {
      return "http://127.0.0.1:" + s.getLocalPort();
    }
  }

  static EsChunks chunks(String url) {
    return new EsChunks(
        new EmbeddingProperties(url, "fake", 1024, 8, null, null, null),
        JsonMapper.builder().build());
  }

  /** pgvector 에는 멀쩡한 문서가 있다. */
  static VectorStore storeWithOneDocument() {
    VectorStore store = mock(VectorStore.class);
    when(store.activeDocuments(any(), anyString(), anyString()))
        .thenReturn(Map.of("a.md", new DocumentState(Set.of("h"), Set.of("a0"), false)));
    return store;
  }

  void assertNothingRetiredOrQueued(EsChunks es) {
    VectorStore store = storeWithOneDocument();
    EmbeddingQueue queue = mock(EmbeddingQueue.class);
    DescribedEmbedding embedding = new DescribedEmbedding(null, "fake", "1");
    Reconciler reconciler = new Reconciler(es, store, queue, embedding);
    DocumentEmbedding sync =
        new DocumentEmbedding(
            es,
            store,
            embedding,
            new EmbeddingProperties("x", "fake", 1024, 8, null, null, null),
            Clock.systemUTC());

    assertThatThrownBy(reconciler::reconcile).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> sync.sync(Scope.OPERATOR, "a.md"))
        .isInstanceOf(RuntimeException.class);
    verify(queue, never()).enqueue(any(), any());
    verify(store, never()).deactivateOthers(any(), anyString(), anyCollection(), any());
    verify(store, never())
        .upsert(any(), any(), anyString(), anyString(), anyString(), any(), any());
  }

  @Test
  void unauthorizedIsAnErrorNotAnEmptyIndex() throws Exception {
    assertNothingRetiredOrQueued(chunks(esAnswering(401)));
  }

  @Test
  void forbiddenIsAnErrorNotAnEmptyIndex() throws Exception {
    assertNothingRetiredOrQueued(chunks(esAnswering(403)));
  }

  @Test
  void connectionFailureIsAnErrorNotAnEmptyIndex() throws Exception {
    // TLS 핸드셰이크 실패도 같은 종류(연결 단계 예외)로 올라온다 — 여기서는 닫힌 포트로 대신한다
    assertNothingRetiredOrQueued(chunks(closedPort()));
  }

  @Test
  void missingIndexSkipsReconcileAndStopsSyncWithoutRetiring() throws Exception {
    EsChunks es = chunks(esAnswering(404));
    VectorStore store = storeWithOneDocument();
    EmbeddingQueue queue = mock(EmbeddingQueue.class);
    DescribedEmbedding embedding = new DescribedEmbedding(null, "fake", "1");

    assertThat(es.activeDocuments(Scope.OPERATOR)).isEmpty();
    assertThat(new Reconciler(es, store, queue, embedding).reconcile()).isZero();
    assertThatThrownBy(
            () ->
                new DocumentEmbedding(
                        es,
                        store,
                        embedding,
                        new EmbeddingProperties("x", "fake", 1024, 8, null, null, null),
                        Clock.systemUTC())
                    .sync(Scope.OPERATOR, "a.md"))
        .isInstanceOf(IllegalStateException.class);
    verify(queue, never()).enqueue(any(), any());
    verify(store, never()).deactivateOthers(any(), anyString(), anyCollection(), any());
  }
}
