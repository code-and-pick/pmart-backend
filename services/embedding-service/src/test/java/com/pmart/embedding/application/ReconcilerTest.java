package com.pmart.embedding.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pmart.embedding.domain.DocumentState;
import com.pmart.embedding.domain.Scope;
import com.pmart.embedding.infrastructure.DescribedEmbedding;
import com.pmart.embedding.infrastructure.EsChunks;
import com.pmart.embedding.infrastructure.VectorStore;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 맞춰 보기 판단(지시서 v2 §4.1) — 청크 일부 빠짐·옛 모델·정상·색인 없음. */
class ReconcilerTest {

  EsChunks es = mock(EsChunks.class);
  VectorStore store = mock(VectorStore.class);
  EmbeddingQueue queue = mock(EmbeddingQueue.class);
  Reconciler reconciler =
      new Reconciler(es, store, queue, new DescribedEmbedding(null, "fake", "1"));

  static DocumentState doc(String hash, Set<String> chunks, boolean stale) {
    return new DocumentState(Set.of(hash), chunks, stale);
  }

  @BeforeEach
  void noCustomerDocs() {
    when(es.activeDocuments(Scope.CUSTOMER)).thenReturn(Optional.of(Map.of()));
    when(store.activeDocuments(Scope.CUSTOMER, "fake", "1")).thenReturn(Map.of());
    when(queue.enqueue(any(), any())).thenReturn(true);
  }

  @Test
  void partialChunkLossIsFoundEvenWhenTheHashIsTheSame() {
    when(es.activeDocuments(Scope.OPERATOR))
        .thenReturn(
            Optional.of(
                Map.of(
                    "a.md", doc("h", Set.of("a0", "a1"), false),
                    "b.md", doc("g", Set.of("b0"), false))));
    when(store.activeDocuments(Scope.OPERATOR, "fake", "1"))
        .thenReturn(
            Map.of(
                "a.md", doc("h", Set.of("a0"), false), // a1 빠짐 — 해시는 같다
                "b.md", doc("g", Set.of("b0"), false)));

    assertThat(reconciler.reconcile()).isEqualTo(1);
    verify(queue).enqueue(Scope.OPERATOR, "a.md");
    verify(queue, never()).enqueue(Scope.OPERATOR, "b.md"); // 정상 문서는 다시 하지 않는다
  }

  @Test
  void vectorsOfAnotherModelVersionAreRedone() {
    when(es.activeDocuments(Scope.OPERATOR))
        .thenReturn(Optional.of(Map.of("a.md", doc("h", Set.of("a0"), false))));
    when(store.activeDocuments(Scope.OPERATOR, "fake", "1"))
        .thenReturn(Map.of("a.md", doc("h", Set.of("a0"), true)));

    assertThat(reconciler.reconcile()).isEqualTo(1);
  }

  @Test
  void missingIndexSkipsTheScopeInsteadOfRetiringEverything() {
    when(es.activeDocuments(Scope.OPERATOR)).thenReturn(Optional.empty());
    when(store.activeDocuments(Scope.OPERATOR, "fake", "1"))
        .thenReturn(Map.of("a.md", doc("h", Set.of("a0"), false)));

    assertThat(reconciler.reconcile()).isZero();
    verify(queue, never()).enqueue(Scope.OPERATOR, "a.md");
  }

  @Test
  void retiredInEsAndNewInEsAreBothQueued() {
    when(es.activeDocuments(Scope.OPERATOR))
        .thenReturn(Optional.of(Map.of("new.md", doc("n", Set.of("n0"), false))));
    when(store.activeDocuments(Scope.OPERATOR, "fake", "1"))
        .thenReturn(Map.of("gone.md", doc("o", Set.of("o0"), false)));

    assertThat(reconciler.reconcile()).isEqualTo(2);
  }
}
