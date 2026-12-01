# 지시서 1011 — 1단계 기준 확정 (2026-12-01)

- 지시서: `docs/rag/product-search-es-first/PMart_Hybrid_Query_최신코드검토_통합보완_클로드작업지시서_20261201_1011.md` §2·§11-1
- 사용자 보완(같은 날): 1단계에서 상품·주문·재고·배송 연결 관계 먼저 확인 / 재임베딩 대상 = 입력 변경 + 벡터 누락·모델 불일치·입력 미검증 / 태그 검토는 선정 근거와 사람 판단 항목만 / 3층 대조 재사용 / 연결표 작성과 실제 연결 구현 구분 / 단계마다 구현·시험·배포·실제 데이터 검증 상태

## 1. 저장소·계약·배포 조합 (2026-12-01 10:3x KST 확인)
| 대상 | 값 | 비고 |
|---|---|---|
| backend origin/main | 5cd6f0ec7 | 작업 폴더는 그 위에 로컬 커밋 3개(작업 A·B 결과, 구동 순서 문서, 지시서 원문) — **push 대기**(사용자 명시 필요) |
| backend 배포 폴더(이미지 빌드 기준) | 5cd6f0ec7 | |
| pmart-config | **ee0e32c**(origin 같음) | 지시서 검토 사본 621dbb3 은 옛것 — 실제 배포는 ee0e32c 의 hybrid-query-service 설정·게이트웨이 업스트림 |
| pmart-clients | d2716727(origin 같음) | `contracts.lock` dart·web 기준 backend **4be12b55b**(이름 바꿈 전), `tools/gen_api.dart` 서비스 목록에 **`rag-query-service`** → §3.1 결함 확인 |
| 실행 이미지 hybrid-query-service(pc4) | `sha256:dd067a8a…`(backend c9efc73b9 빌드) | 이름 바꿈 배포 그대로 |
| 실행 이미지 api-gateway(pc4) | `sha256:e229b262…` | 라우트는 config ee0e32c(hybrid-query 업스트림) |
| Vault | `config/hybrid-query-service,lan` 5필드, 스냅샷 093729(링크 SHA 확인, 그 뒤 변경 없음) | |

## 2. 이미 끝난 것 — 다시 하지 않음(§2.2)
이름 바꿈(코드·계약·설정·DB·Vault·게이트웨이) / 상품 조회 진입점 전부 hybrid-query / 생성 동시 처리 상한 4 / Java·Python semanticHash 일치 시험 / 최근 주문 ES·선택 주문 질문 / 직원 이력·고객 미보관 / 작업 C 전수 대조(505·2,525) / 작업 A 3층 대조(아래 재사용) / D 결정 반영(화장지 2개 판매 중지 반영·검색 제외, 나랑드사이다 의도적 미판매).

### 작업 A 3층 대조 — 재사용 근거
| 층 | 원천 | 대상 | 기준 시각 | 결과 |
|---|---|---|---|---|
| 리뷰 원천 → storefront | review-service 공개 요약 ↔ review_rating(삭제 아님) | 상품 505, 공개 리뷰 612 | 2026-12-01 00:47 UTC | 505/505 |
| 주문 원천 → storefront | order 내보내기 O-14(줄: 원래−출고 전 취소−반품) ↔ sku_sales_line | 확정 주문 줄 294 | 같음 | 292/294(11-10 주문 하나 — 사용자 (나) 기록만, 12-10 창 밖) |
| storefront 입력 → 계산 | 같은 정책(30일·20·4.0·반올림) ↔ product_ranking_signal | 상품 505 | 지금 / 마지막 04:40 KST | 505/505 |
| 계산 → ES | product_ranking_signal ↔ products 정렬 칸 5개 | 신호 504 | 같음 | 504/504 |
결과 파일 `docs/rag/verification/2026-12-01/ranking-audit/before/`. 남은 것: ES 에 집계 시각·창 일수 메타 없음(§4.3-6), 경계 시험(§4.3-9).

## 3. 상품·주문·재고·배송 데이터 연결 관계(이번에 손대는 범위)
| 범주 | 정본 소유 | 사건·토픽 | ES 쓰기 주체 → 색인 | 읽는 쪽(온라인) | 과거 데이터·대조 경로 | 확인한 공백 |
|---|---|---|---|---|---|---|
| 상품 기본·판매 상태·카테고리 | product-service | commerce.product.v1 | Logstash search-index → products / search-service CategoryCopy → search-categories | hybrid-query 상품 검색·필터 | Kafka 재생(REINDEX.md), product API(대조) | 대표 SKU 를 계약이 표시하지 않음(상세 skus[0]) — §4.2 C-1 |
| 상품 콘텐츠(이름·설명·원재료·영양) | product-content-service | commerce.product.v1(ProductVersionPublished 등) | Logstash → products | 같음 | 같음, content API | 다중 옵션 연결은 SKU·옵션 1개일 때만 — C-4 |
| 가격 | pricing-service | commerce.pricing.v1 | Logstash → sku-prices·products.basePrice | 같음 | `/prices`(대조) | 대표 외 SKU 값 대조 없음 — C-2 |
| 할인 | promotion-service | commerce.sku-display-discount.v1 | Logstash → sku-discounts | 같음 | `/internal/price-discounts`(대조) | 대조 도구가 실제 비교에 size=5000 사본 — §3.2 |
| 정렬 신호 | storefront-service(리뷰·주문 집계) | commerce.product-ranking.v1 | Logstash → products 정렬 칸 | 정렬 | `ranking-signal-republications`(재발행, 쓰기) | 집계 시각 메타 없음 — §4.3 |
| 센터 취급 | mfc-inventory | mfc.sku-handling.v1 | Logstash → products.carriedMfcIds | 센터 필터 | `/internal/availability-exports`(발행 값) | 현재 설정 정본 내보내기 없음 — C-3 |
| 판매 가능 수량 | mfc-inventory | mfc.inventory.v1(SkuAvailabilityChanged·Checkpoint) | search-service SkuAvailabilityProjection → sku-availability(+센터 _checkpoint) | 상품 카드 판매 가능 | AvailabilityBackfill(내보내기) | 현재 원천 대조 없음 — C-3 |
| AI 태그·상품 벡터 | search-service(파생) | — | SemanticEnricher → products.aiTags·semanticVector | 상품 의미 검색 | 의미 칸 복사(semantic-copy.py) | 입력 해시·태그 경계 없음 — §4.4 |
| 주문 | order-service | order.order.v1(Confirmed·PreparationStarted·PartiallyDelivered·Completed·Cancelled·LineQuantityChanged·Expired·StatusChanged) | search-service OrderSearchProjection → order-search | hybrid-query 주문 질문·최근 주문 | OrderBackfill(O-14 내보내기) | 고객 앱 전체 주문 목록은 아직 order API — §7 |
| 배송 | delivery-*(dispatch·execution·tracking) | delivery 토픽(검색이 구독 안 함) | **order-search 에 직접 없음** — 주문 사건의 상태(IN_DELIVERY·PARTIALLY_DELIVERED·COMPLETED)·도착 예정 시간대만 | 주문 답의 상태 문구 | — | 배송 상세(배차·위치·완료 시각)는 ES 미연결 — §9 연결표에 "미연결"로 |

## 4. 재임베딩 대상 기준(§4.4·사용자 보완)
다음 중 하나라도 해당하면 대상: (1) 입력 변경(태그·이름·카테고리·설명) (2) 벡터 누락 (3) 모델·판 불일치 (4) **기존 입력 미검증** — 지금 태그 있는 190 상품은 태그가 해시에 없어 전부 (4). 입력 해시를 저장한 뒤 이 상품들은 한 번 다시 만들고, 그 뒤로는 (1)~(3)만.

## 5. 태그 검토
`tag-review-request.md` — 자동 처리 13(사람 판단 불필요) / 사람 판단 37 / 자동 통과 표본 30. 판단을 기다리는 동안 B 의 다른 개발(입력 해시·배열 저장·확정 태그 보관)은 계속한다.

## 6. 상태
| 항목 | 구현 | 시험 | 배포 | 실제 데이터 검증 |
|---|---|---|---|---|
| 1단계 기준 확정 | 문서 | — | — | LAN 이미지·config·Vault 직접 확인 |
