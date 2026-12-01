package com.pmart.hybridquery.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 질문 검색 설정({@code pmart.rag-query}, 정본 pmart-config). 기준값은 ES-First 2차 검증에서 dev+회귀로 고정한 값
 * (docs/rag/verification/2026-11-28/es-first-v2/config.json) — 바꾸면 새 dev·final 질문군으로 다시 잰다.
 *
 * @param elasticsearchUrl ES(rag-operator·rag-customer)
 * @param embeddingUrl embedding-service 주소(벡터 검색 {@code /api/v1/internal/vector-searches})
 * @param policyBoost 운영자 검색에서 POLICY 문서 점수 곱(정렬에만 — 판정은 원래 점수)
 * @param candidates BM25 후보 수(가중치로 다시 정렬하는 창)
 * @param minCoverage ES 종료: 핵심어 비율 하한
 * @param minRelGap ES 종료: 1·2위 상대 점수 차 하한
 * @param cards ES 에서 끝낼 때 돌려줄 카드 수
 * @param noAnswerCosine 넘긴 질문: 벡터 1위 코사인이 이보다 낮으면 답변 불가
 * @param rrfK RRF 상수
 * @param timeout ES·embedding-service 호출 시간 제한
 * @param generation ③ 답 생성(벡터까지 간 질문만). 없으면 꺼짐
 */
@ConfigurationProperties("pmart.rag-query")
public record RagQueryProperties(
    String elasticsearchUrl,
    String embeddingUrl,
    double policyBoost,
    int candidates,
    double minCoverage,
    double minRelGap,
    int cards,
    double noAnswerCosine,
    int rrfK,
    Duration timeout,
    Generation generation,
    @org.jspecify.annotations.Nullable Orders orders) {

  /**
   * 주문 질문(ADR-0103 E-1, 2026-11-30). 꺼져 있으면 지금처럼 문서만.
   *
   * @param alias 주문 검색 색인 별칭(기본 order-search)
   * @param size 고객이 번호 없이 물을 때 보여 줄 최근 주문 수(기본 3)
   */
  public record Orders(
      boolean enabled,
      String alias,
      int size,
      com.pmart.common.web.@org.jspecify.annotations.Nullable ElasticsearchAccess elasticsearch) {
    // elasticsearch: 주문 읽기 전용 ES 계정(2026-11-30 사용자 "주문읽기도 떼어내줘" — order-search* 읽기만). 비면 서비스 계정
    // (pmart.elasticsearch.*) 그대로. 묶음 이름이 비면 서비스의 묶음을 물려받는다
    public Orders {
      if (alias == null || alias.isBlank()) {
        alias = "order-search";
      }
      if (size <= 0) {
        size = 3;
      }
    }
  }

  public boolean ordersEnabled() {
    return orders != null && orders.enabled();
  }

  /** 답 생성 설정 — 값은 옛 RAG 생성 설정과 같다(qwen3:4b, 온도 0.2, 문맥 8192, 생각 모드 끔, 25s). */
  public record Generation(
      boolean enabled,
      String ollamaBaseUrl,
      String model,
      double temperature,
      int numCtx,
      String keepAlive,
      Duration timeout,
      boolean think,
      boolean atEsExit,
      int maxConcurrent) {
    // atEsExit: ES 에서 끝난 직원 질문에도 답을 만든다 — 생각 단계는 끄고(빠르게, 근거가 확실한 질문). 2026-11-30 사용자 "(다)로 진행해줘"
    // — 업무 도우미가 쉬운 질문에 근거 카드만 내던 것. 기본 꺼짐
    // think: Qwen3 생각 단계(2026-11-30 사용자 "켜고 싶은데" → 스위치만, 기본 꺼짐 — 측정 뒤 켠다). 켜면 Ollama 가 생각 글을
    // message.thinking 에 따로 준다(답 본문·검사는 그대로). 느려진다(25초 제한 — 넘으면 근거만)
    public Generation {
      if (ollamaBaseUrl == null || ollamaBaseUrl.isBlank()) {
        ollamaBaseUrl = "http://localhost:11434";
      }
      if (model == null || model.isBlank()) {
        model = "qwen3:4b";
      }
      if (numCtx <= 0) {
        numCtx = 8192;
      }
      if (keepAlive == null || keepAlive.isBlank()) {
        keepAlive = "24h";
      }
      if (timeout == null) {
        timeout = Duration.ofSeconds(25);
      }
      // 답 생성 동시 처리 상한(2026-12-01 사용자 "올라마 추천대로 해줘" — 4). 넘으면 기다리지 않고 근거만(ADR-0106 조건 6:
      // 답 생성이 몰려도 자동완성·상품 검색이 같은 서버 스레드를 기다리지 않게)
      if (maxConcurrent <= 0) {
        maxConcurrent = 4;
      }
    }
  }

  public RagQueryProperties {
    if (generation == null) {
      generation = new Generation(false, null, null, 0.2, 0, null, null, false, false, 0);
    }
    if (elasticsearchUrl == null || elasticsearchUrl.isBlank()) {
      elasticsearchUrl = "http://localhost:9200";
    }
    if (embeddingUrl == null || embeddingUrl.isBlank()) {
      embeddingUrl = "http://localhost:8516";
    }
    if (policyBoost <= 0) {
      policyBoost = 1.0;
    }
    if (candidates <= 0) {
      candidates = 20;
    }
    if (cards <= 0) {
      cards = 3;
    }
    if (rrfK <= 0) {
      rrfK = 60;
    }
    if (timeout == null) {
      timeout = Duration.ofSeconds(30);
    }
  }
}
