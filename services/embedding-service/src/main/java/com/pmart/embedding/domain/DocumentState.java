package com.pmart.embedding.domain;

import java.util.Set;

/**
 * 맞춰 보기({@code Reconciler})용 문서 한 개의 상태 — 판 해시만 보면 청크 일부가 빠져도 같아 보인다(2026-11-30 지시서 v2 §4.1). 그래서
 * ACTIVE chunkId 집합까지 비교하고, pgvector 쪽은 지금 모델 판이 아닌 벡터가 섞였는지도 본다.
 *
 * @param hashes 문서 판 해시(contentSha256) — 정상이면 하나, 바뀌는 중이면 여럿
 * @param chunkIds ACTIVE 청크 ID
 * @param staleModel pgvector 쪽에 지금 모델·판이 아닌 ACTIVE 벡터가 있음(ES 쪽은 늘 false)
 */
public record DocumentState(Set<String> hashes, Set<String> chunkIds, boolean staleModel) {

  public DocumentState {
    hashes = Set.copyOf(hashes);
    chunkIds = Set.copyOf(chunkIds);
  }

  /** ES 의 상태(정본)와 pgvector 의 상태가 같아 다시 맞출 필요가 없는가. */
  public static boolean inSync(DocumentState es, DocumentState db) {
    return es != null
        && db != null
        && !db.staleModel()
        && es.hashes().equals(db.hashes())
        && es.chunkIds().equals(db.chunkIds());
  }
}
