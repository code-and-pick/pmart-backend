# 작업 A — 정렬 신호 3층 대조 (2026-12-01, 지시서 0559 §4)

- 지시서: `docs/rag/product-search-es-first/directive-2026-12-01-0559-followup.md` — 순서 D → C → **A** → B
- 도구: `deploy/lan/checks/ranking_audit.py`(읽기만 — 재발행·변경 없음). 결과 `before/summary.json`·`before/findings.json`
- 기준 시각 2026-12-01 00:47 UTC, 마지막 일일 재계산 2026-11-30 19:40 UTC(= 12-01 04:40 KST)
- 정책: 판매 창 30일·별점 사전 개수 20·사전 평균 4.0(pmart-config storefront-service.yml), 평균 소수 1자리·점수 소수 4자리 반올림(RankingRules)
- 출처: storefront 표는 운영 읽기 조회(ssh → pc2 postgres storefront_service — display_product·review_rating·sku_sales_line·product_ranking_signal, 읽기 SQL 만), 리뷰 원천 = review-service `GET /products/{id}/reviews` 요약(공개 리뷰 건수·평균), 주문 원천 = order-service `GET /internal/order-search-exports`(O-14, 줄마다 원래·출고 전 취소·반품), ES = products(ops-read). 고객 ID·주문 원문은 결과에 넣지 않았다.

## 결과
| 층 | 대상 | 검사 | 통과 | 불일치 | 비고 |
|---|---|---|---|---|---|
| 1a 리뷰 원천 → storefront | 상품 505(공개 리뷰 612) | 505 | 505 | 0 | 건수·평균 모두 같음 |
| 1b 주문 원천 → storefront | 확정 주문 줄 294 | 294 | 292 | **2** | 아래 — storefront 에 없음 |
| 2 storefront 입력 → 계산 | 상품 505 | 505 | 505 | 0 | 신호 504 + 신호 없음 1(리뷰·판매 없음 = 정상) |
| 3 계산 → ES | 신호 504 | 504 | 504 | 0 | ratingCount·ratingAverage·ratingScore·salesWindow·signalsVersion 모두 같음, ES 에만 남은 신호 0 |

- 확정 주문 줄 294 중 storefront 판매 줄 283: 차이 11 = 순 수량 0(전부 취소·반품)이라 판매 줄을 만들지 않는 9 + 아래 2.
- 신호 없는 1 상품은 리뷰 0·판매 0 — 신호를 내지 않는 게 정상(색인 기본값 = 없음, RankingSignals 분기).

## 불일치 2건 — 원인
- 주문 하나(ORD-0e67de38…, 2026-11-10 확정·COMPLETED)의 두 줄: B-00000463 순 2개, E-00000496 순 5개. storefront `sku_sales_line` 에 없다.
- storefront 정렬 신호 표(V7)는 **2026-11-19** 에 생겼고 판매 줄 가장 이른 확정 시각은 11-16 — 그보다 앞선 이 주문의 사건은 storefront 가 받지 못했다(소비 시작 전·Kafka 보존 밖). 이후 확정분은 모두 들어와 있다(1b 나머지 통과).
- 영향: 대표 SKU 가 두 SKU 인 상품 2개의 판매 창(salesWindow)이 각각 2·5 적다. 판매 창 30일이라 **2026-12-10 에 저절로 창 밖으로 나간다**.
- 보완 방법 — **사용자 결정 (나) 기록만**(2026-12-01 "(나)로 하고"): 12-10 에 판매 창 밖으로 나가는 과거 공백. 참고했던 선택지: (가) storefront 에 주문 내보내기(O-14)로 판매 줄을 채우는 백필 경로를 더해 두 줄을 넣고 재계산·발행 / (나) 12-10 에 사라지는 과거 공백으로 기록만. Kafka 재생으로는 복구할 수 없다(보존 밖).

## 남은 것
- 정렬 결과(게이트웨이 상품 검색, 20개씩 두 쪽): 인기·별점·리뷰 수·가격 낮은 순 모두 겹침 0(커서 연속). 별점순 1위 = 평균 4.1·리뷰 480(점수 ≈4.10)이 평균 5.0·리뷰 1(점수 ≈4.05)보다 위 — 베이지안 점수 정책대로.
- 판매량은 지금 계약대로 대표 SKU 기준이다 — 전체 옵션 판매 합산은 정책 변경이라 하지 않는다.
