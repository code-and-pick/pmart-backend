package com.pmart.hybridquery.domain;

import org.jspecify.annotations.Nullable;

/**
 * 검색 결과 청크 하나.
 *
 * @param chunkId 청크 ID(ES·pgvector 같은 값)
 * @param documentId 문서 ID(저장소 경로)
 * @param sectionPath 문서 제목 > 절 제목
 * @param heading 절 제목(FAQ 면 질문 문장)
 * @param documentType POLICY·REFERENCE·APP_GUIDE·FAQ(ES 색인 v2), 벡터 결과는 null
 * @param raw 원래 점수(BM25 _score 또는 벡터 코사인) — 판정은 이것으로
 * @param score 정렬에 쓴 점수(가중치 반영 또는 RRF) — 판정에 쓰지 않는다
 * @param content 청크 본문 — 화면에 근거를 보여 주려고 <b>응답에 담는 카드에만</b> 채운다(검색 중에는 null)
 */
public record SearchHit(
    String chunkId,
    String documentId,
    String sectionPath,
    String heading,
    @Nullable String documentType,
    double raw,
    double score,
    @Nullable String content) {

  public SearchHit(
      String chunkId,
      String documentId,
      String sectionPath,
      String heading,
      @Nullable String documentType,
      double raw,
      double score) {
    this(chunkId, documentId, sectionPath, heading, documentType, raw, score, null);
  }

  /**
   * FAQ 조각이면 {@code GET /rag-faqs/{faqId}} 와 같은 ID(BR-117, 계약 0.18.0 — 2026-12-02 사용자 "BR 117
   * 진행해줘"), 아니면 null. FaqCatalog 와 같은 규칙({@link FaqRules}: 분류 = 파일 이름, 질문 = 절 제목에서 지위 태그를 뗀 것). 벡터
   * 결과는 documentType 이 null 이라 문서 경로(…/faq/…)로도 본다.
   */
  /**
   * 고객 앱 안내 문서(APP_GUIDE)면 같은 내용의 앱 화면 이름(BR-118, 계약 0.19.0 — {@link AppScreens}), 아니면 null. 벡터 결과는
   * documentType 이 null 이라 문서 경로로만 본다.
   */
  @com.fasterxml.jackson.annotation.JsonProperty("appScreen")
  public @Nullable String appScreen() {
    if (documentType != null && !"APP_GUIDE".equals(documentType)) {
      return null;
    }
    return AppScreens.of(documentId);
  }

  @com.fasterxml.jackson.annotation.JsonProperty("faqId")
  public @Nullable String faqId() {
    boolean faq =
        "FAQ".equals(documentType)
            || (documentType == null && documentId != null && documentId.contains("faq/"));
    if (!faq || heading == null || heading.isBlank()) {
      return null;
    }
    String category = FaqRules.category(documentId);
    return category == null ? null : FaqRules.faqId(category, FaqRules.question(heading));
  }

  public SearchHit withScore(double s) {
    return new SearchHit(chunkId, documentId, sectionPath, heading, documentType, raw, s, content);
  }

  public SearchHit withContent(@Nullable String text) {
    return new SearchHit(chunkId, documentId, sectionPath, heading, documentType, raw, score, text);
  }
}
