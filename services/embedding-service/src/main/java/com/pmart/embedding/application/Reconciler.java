package com.pmart.embedding.application;

import com.pmart.embedding.domain.DocumentState;
import com.pmart.embedding.domain.Scope;
import com.pmart.embedding.infrastructure.DescribedEmbedding;
import com.pmart.embedding.infrastructure.EsChunks;
import com.pmart.embedding.infrastructure.VectorStore;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 맞춰 보기: ES 의 ACTIVE 문서와 pgvector 의 ACTIVE 문서를 비교해 다른 문서를 일 줄에 넣는다 — 알림을 놓쳤거나(이 서비스가 꺼져 있던 동안) 임베딩이
 * 실패한 문서를 채운다. 뜰 때 한 번, 그 뒤 {@code reconcile-interval} 마다.
 *
 * <p>다르다 = 판 해시가 다르거나, <b>ACTIVE chunkId 집합이 다르거나</b>(청크 일부만 빠진 경우 — 해시만 보면 같아 보였다, 지시서 v2 §4.1),
 * 지금 모델·판이 아닌 벡터가 섞였을 때. 정상 문서는 넣지 않는다(다시 임베딩하지 않음). 범위의 ES 색인이 없으면 그 범위는 건너뛴다(빈 ES 를 "모든 문서가
 * 내려짐"으로 읽지 않는다).
 */
@Component
public class Reconciler {

  private static final Logger log = LoggerFactory.getLogger(Reconciler.class);

  private final EsChunks es;
  private final VectorStore store;
  private final EmbeddingQueue queue;
  private final DescribedEmbedding embedding;

  public Reconciler(
      EsChunks es, VectorStore store, EmbeddingQueue queue, DescribedEmbedding embedding) {
    this.es = es;
    this.store = store;
    this.queue = queue;
    this.embedding = embedding;
  }

  @EventListener(ApplicationReadyEvent.class)
  void onStart() {
    reconcileQuietly();
  }

  @Scheduled(
      initialDelayString = "${pmart.embedding.reconcile-interval:PT10M}",
      fixedDelayString = "${pmart.embedding.reconcile-interval:PT10M}")
  void scheduled() {
    reconcileQuietly();
  }

  void reconcileQuietly() {
    try {
      int n = reconcile();
      if (n > 0) {
        log.info("맞춰 보기 — 다른 문서 {}건을 일 줄에 넣음", n);
      }
    } catch (RuntimeException e) {
      log.warn("맞춰 보기 실패(다음 주기에 다시) cause={}", e.toString());
    }
  }

  /** 일 줄에 넣은 문서 수. */
  public int reconcile() {
    int n = 0;
    for (Scope s : Scope.values()) {
      Optional<Map<String, DocumentState>> esDocs = es.activeDocuments(s);
      if (esDocs.isEmpty()) {
        log.warn("맞춰 보기 — {} 색인 없음, 이 범위는 건너뜀", s.alias());
        continue;
      }
      Map<String, DocumentState> inEs = esDocs.get();
      Map<String, DocumentState> inDb =
          store.activeDocuments(s, embedding.name(), embedding.version());
      Set<String> docs = new HashSet<>(inEs.keySet());
      docs.addAll(inDb.keySet());
      for (String d : docs) {
        if (!DocumentState.inSync(inEs.get(d), inDb.get(d)) && queue.enqueue(s, d)) {
          n++;
        }
      }
    }
    return n;
  }
}
