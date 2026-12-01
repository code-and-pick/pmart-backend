# 지시서 1011 — 완료 보고(§12, 2026-12-01 21:50 KST, PC 1 백엔드)

**이 보고 = 지시서 범위를 어디까지 했는지의 기록.** "전 영역 통합 완료"가 아니다(§9 표는 표만). 실행하지 않은 시험·대조는 미실행으로 적었다.

## 1. 기준 판(실제 사용·배포)

| 저장소/대상 | 판 | 비고 |
|---|---|---|
| backend main | `438b628d6` | 이 보고 시점 |
| pmart-config | `7fb2c63` | search-service `claimSearchEvents` 바인딩까지 |
| pmart-clients main | `f8b244c7` | `contracts.lock` hybrid-query-service = `7d05f6acb`(0.17.1). 0.17.2 는 설명만 — 다시 생성 불필요 |
| hybrid-query-service(pc4) | 계약 0.17.2, 이미지 `438b628d6`(digest `sha256:e26e50a5…`) | 2026-12-01 21:28 배포, Prometheus 수집 확인 |
| search-service(pc2) | 계약 0.19.0(claim-search) | 마지막 서비스 변경 `e0579c98b`, 이미지 `sha256:803b21a7…` |
| claim-service(pc2) | 계약 0.16.0(claim-search-exports) | 마지막 변경 `b92ba2c41`, 이미지 `sha256:d91b0490…` |
| order-service(pc2) | 계약 0.28.0(order-search-exports) | 이미지 `sha256:43f6aafa…` |
| 상품 색인 | `products-v12`(별칭 전환 12-01 01:41), Logstash 그룹 `search-index-logstash-v12` | `products-v11` 은 되돌림용으로 남김(삭제는 사용자가 미룸) |

search-service·claim-service·order-service 의 배포 판은 이미지 digest 로만 적었다(actuator 에 git 판이 없음 — 커밋은 "마지막 서비스 변경").

## 2. 항목별 상태

| 지시서 | 상태 | 근거 |
|---|---|---|
| §3.1 계약 생성 경로 | **완료(클라이언트 반영)** | clients `gen_api.dart`·`contracts.lock` 이 hybrid-query-service, 패키지 `pmart_api_hybrid_query`. 앱 컴파일은 PC1 프론트 담당 — 이 세션에서 **미확인** |
| §3.2 할인 5,000건 | 완료 | 비교 입력을 쪽 넘김 전체로, `test_product_audit.py` 5 통과(5,001 마지막 쪽 불일치 잡음·옛 방식은 놓침), LAN 재대조 활성 할인 원천 0 = ES 0, 505 SKU 비교 |
| §3.3 grounded 검사 | 완료 | `OllamaAnswer.check` — 누락·false·잘못된 근거 ID·숫자 바꿔치기 부정 사례 단위 시험, 탈락 사유 지표 `pmart.rag.generation.dropped{reason}`. hybrid-query 통합 시험 전체 통과(12-01 저녁) |
| §4.1 D | 완료 | 화장지 2 상품 SALE_STOP(AP-e7f9b193·AP-aa2d1f63 사용자 승인) → 검색 "화장지" 0건, 나랑드사이다 INTENTIONALLY_NOT_SOLD 유지 |
| §4.2 C-1~C-3·C-5 | 완료 | 아래 §3 |
| §4.2 C-4 다중 옵션 | **일부** | 전체 SKU(`skuIds`)·대표 표시(`skus[].representative`)·옵션 완전성·쪽 넘김(MultiOptionAvailabilityIT 옵션 2,100) 완료. **옵션 조합 → SKU 관계(OPTION_COMBINATION)는 계약에 없음**, product-content 는 SKU·옵션 1개일 때만 연결. LAN 다중 SKU 상품 0개 — 운영 검증 대상 없음 |
| §4.3 A 정렬 신호 | 완료 | 아래 §3. 12-02 다시 내기 뒤 재대조: 층 2·3 불일치 0, 출처 시각 칸 없음 0 |
| §4.4 B 태그·벡터 | 완료(재측정 안 함) | 근거 대조(tag_audit) → 사람 결정 `tag-decisions.json`(결정 41 중 37 다시 만듦, 지운 말 남음 0), 실제 입력 해시·태그 배열(`d41cc70b6`). 재임베딩 뒤 태그↔벡터 정합성 전수 재측정은 **안 함** |
| §5 백필 공통 | 완료 | 주문 99/99(BF-a259f5c1), 클레임 55 = 원천 55(claim_audit 불일치 0), 재실행 쓰기 0 |
| §6 의도·조건 | 완료 | intent-cases.txt 70문항 전부, 가격·영양·취향 낱말 조건. 알레르기 빼기·맛은 사용자 결정으로 거르지 않음 |
| §7 전체 주문 목록 | 완료 | 게이트웨이 `GET /orders` 만 전환, 그림자 비교 7조건 불일치 0 |
| §8.1~8.3 | 완료 | 카테고리 P@10 1.000, 코드 비교표(모델 문장 없음), 주문 사실 묶음 + 확인 질문 + 그 주문의 클레임, 주문 기준 시각 `factsAsOf` 따로 |
| §8.4 예산 | **사용자가 미룸** | README §17 |
| §9 연결표 | 표 갱신만 | `s9-41-area-connection-table.md` — 배포·검증 8·일부 7·미연결 19·정책상 제외 3·원본 미확인 4 |
| §10.1 평가 | 일부 | 아래 §4 |
| §10.2 관측 | 완료(최소) | 지표 배포. 온라인 질문 ↔ 배치 태그·임베딩 우선순위·동시성은 **바꾸지 않음** — 사용자 결정 "실제 지표로 병목이 확인될 때만"(12-01) |
| 상품 asOf | 완료(문서만) | 계약 0.17.2: 센터 없는 검색 asOf = 응답 시각, 원본 최신성 보장 아님. 신선도 구조 없음(사용자 결정) |

## 3. 데이터 대조 숫자

- **상품·SKU·센터(audit-c3, 16:40 KST)**: 원천 상품 505(6쪽, 중복 0), ES 505(ES에만 0). SKU 505 = 상품 505(전부 단일 SKU, 다중 0). 대상 센터 = center-master ACTIVE MFC 5(BJG·BNG·CHC·MOKPO·SEJ), CDC01 제외(MFC 재고 대상 아님). 취급 2,525 = 발행 2,525 = ES 2,530(센터 체크포인트 5 포함), ES 잔존 0, 취급 행 없음 9(= 꺼짐, 사용자 결정). 가격 504(원천 미설정 1 = 나랑드사이다). 할인 활성 0 = 0, 비교 SKU 505.
- **분류**: 문제 없는 상품 502, INTENTIONALLY_EXCLUDED 3 상품(필드 4 — 취급 3·기본가 1), SOURCE_DATA_GAP 2 상품(primaryCategoryId — 판매 중지된 화장지 2).
- **정렬 신호(audit-a, 12:38 KST, 기준 집계 12-01 04:40)**: 상품 505·ES 505·리뷰 활성 612행(505 상품)·신호 504(신호 없음 정상 1). 층 2·3(storefront ↔ ES) 불일치 0. 층 1(원천 ↔ storefront) `ES_DOCUMENT_MISSING:sku_sales_line` 2(주문 내보내기 확정 줄 294 vs storefront 판매 줄 283). ES 출처 시각 칸 없음 504 → 12-02 04:40 집계부터 채워짐(재대조 대상).
- **정렬 신호 재대조(12-02 05:07 KST, 기준 집계 12-02 04:40)**: 숫자 같음 — 상품 505·ES 505·리뷰 612·신호 504, 층 2·3 불일치 0, 층 1 `ES_DOCUMENT_MISSING:sku_sales_line` 2(294 vs 283) 그대로. **ES 출처 시각 칸 없음 504 그대로** — 위 "04:40 부터 채워짐"은 틀린 예상이었다. 04:40 집계(`RankingSignals`)는 값이 바뀐 상품만 사건을 내는데 storefront 로그가 "바뀐 상품 0" → 사건 0 → ES 칸이 안 채워짐. 채우려면 내부 `POST /internal/storefront/ranking-signal-republications`(전부 버전 올려 다시 냄, 505건) — LAN 운영 작업이라 사용자 승인 뒤.
- **다시 내기 뒤 재대조(12-02 05:58 다시 내기 `{published: 505}`, 사용자 승인 / 05:58 재대조)**: **ES 출처 시각 칸 없음 0**, 층 2·3 불일치 0(이제 출처 시각·집계 기간까지 비교), 층 1 `sku_sales_line` 2 그대로. 신호 505(다시 내기가 신호 없던 1 상품도 0 값으로 냄 — 신호 없음 정상 0).

## 4. 평가·시험

- **LAN 평가(`hybrid_1011_eval.py`, 12-01 21:35 배포 뒤)**: 카테고리 Precision@10 1.000(8 질의), 가격 조건 위반 0(5), 의도 7/7, 접근 3/3. 지연 p50/p95(ms): 상품 51.7/65.1, 벡터 보완 63.6/193.8, 질문 72.7/336.1, 주문 목록 31.1/32.1. 표본이 작다.
- **LAN 클레임**: 상담원 + 주문번호 → 그 주문 클레임, 번호 없음 → 문서 답, 남의 번호 → 0건.
- **실행한 시험(12-01)**: hybrid-query test·integrationTest 통과(지표 변경 뒤), search-service OrderBackfillIT(클레임 백필 포함), `test_product_audit.py` 5, IntentCasesTest 70.
- **LAN 에서 확인 안 한 것(시험으로만)**: 장애 주입(임베딩 지연·생성 과부하·ES 오류 — HybridFallbackIT), 다중 옵션(MultiOptionAvailabilityIT), 남의 커서·범위 밖 센터(OrderQuestionIT), 주문 있는 고객의 고른 주문 질문(그림자 비교·통합 시험). Recall@K 계산 안 함.
- **전체 저장소 `check` 는 돌리지 않음** — 바꾼 서비스만.

## 5. 조회 가능 vs 생성 답변 가능

| 대상 | 조회(ES 사본) | 생성 문장 |
|---|---|---|
| 상품 검색·비교 | 가능(비교는 코드 표) | 없음 — 고객 생성 꺼짐 |
| 내 주문 목록·상태 | 가능(본인 범위) | 템플릿 문장만 |
| 클레임 진행 | 가능(고객 본인·상담원은 주문번호) | 템플릿 문장만 |
| 정책 문서 | 가능 | 직원만(근거 검사 통과 때) |
| 결제·배송 | 별도 색인 없음(사용자 결정) — 환불은 클레임 사본 | 없음 |

## 6. 남은 일
1. (끝 12-02) ES 출처 시각 칸 — 순위 신호 다시 내기 뒤 없음 0(§3). 남은 것은 층 1 `sku_sales_line` 2건 차이(원인 미조사).
2. C-4 옵션 조합 계약 — product-content 옵션 모델과 함께(지금 운영 영향 없음).
3. 검색 색인 소비 지연 경보·Grafana 패널 — 결제 경보 작업(미커밋) 뒤.
4. 태그↔벡터 정합성 전수 재측정(재임베딩 뒤).
5. 옛 search-service 조회 코드·`products-v11` 정리(사용자가 12-08 무렵으로 미룸) — 그 전에 SearchHousekeeping·TermDictionary 를 hybrid-query 로 옮겨야 함.
