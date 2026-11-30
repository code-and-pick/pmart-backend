# 상품 검색 ES First 전환 — 1단계 정리 (차이·의존·연결표·기능 목록·기준 결과)

- 작성: Claude(PC 1 백엔드 세션), 2026-11-30 저녁. 코드 변경 없음(조사·계획).
- 근거: 사용자 업로드 지시서 "PMart 상품 검색을 통합 ES First RAG 흐름으로 전환하는 작업 지시서"(2026-11-30 18:26).
- 결정(사용자 2026-11-30): **(가) 상품 검색을 rag-query 로 옮긴다**(교정·동의어·정렬·필터·커서·유사 상품·검색 기록 포함). 상품 검색 전용 ES 계정 `pmart-rag-product`(오늘 만듦 — products·sku-*·동의어/사전 읽기, search-log·search-recent 쓰기). 검색 기록 쓰기는 rag-query 로, 동의어·사전 관리(승인 반영)는 search-service 그대로. 판매 가능 원천은 MFC 영역(PC 3)에 요청(IV-11). 평가셋은 세션 초안 + 사용자 정답 검토.
- 같은 ES(pc3 es-search)에 products·sku-*·rag-*·order-search 가 다 있다 — 데이터 위치가 아니라 **기능 코드 이전과 ES 에 없는 데이터 준비**가 일이다.

## 1. 지금 요청 경로 (2026-11-30 실제)

```
고객앱 GET /api/v1/search/products?q&mfcId&sort&filters&…  (공개 — 비회원 가능)
 → api-gateway → search-service SearchController.searchProducts
   → CorrectedSearch(오타 교정: search-terms 사전) → ProductSearch
       ES 요청 하나에 키워드 query + knn(QueryVectors → pc2 ollama qwen3-embedding, 1.5초 제한) — 초성·할인율순만 kNN 없음
       + 할인 사본 sku-discounts(쪽의 대표 SKU) · onSale 은 sku-discounts 먼저 읽어 거름
       + categoryPath: CategoryTreeClient(product-service /categories/tree 5분 사본)
   → SearchActivity(첫 쪽·q 있음 — search-log·search-recent 에 비동기 쓰기, 검색자 HMAC 키 pmart.search.searcher-hash-key)
   → 0건이면 ProductSearch.similar
   → ProductAvailability → product-content 카드 일괄 API(100건씩) → (product-content 안) mfc-inventory GET /internal/availability
```
인접 경로(같은 search-service, 이번 범위 밖으로 둘지 정함): `/search/suggestions`(자동완성·인기 키워드), `/search/filters`(집계 + product-service 필터 패널), `/search/category-images`, `/me/recent-searches`, 운영 `/search/zero-result-keywords`·`/search/synonym-rules*`.

## 2. 온라인 업무 API·외부 의존 (없앨 대상)

| 의존 | 어디서 | 무엇을 위해 | 없애는 방법 |
|---|---|---|---|
| product-content 카드 API → mfc-inventory `/internal/availability` | `ProductAvailability`·`ContentAvailabilityClient` | 판매 가능·`lowStockQty` | **IV-11** 이벤트·내보내기 → ES 판매 가능 사본(아래 §3) |
| product-service `/categories/tree`·`/categories/{id}/filters` | `CategoryTreeClient` | 결과 `categoryPath`, `/search/filters` 패널 이름 | `CategoryChanged`(treeVersion·filterGroupCount 포함)를 받아 **트리·패널 ES 사본** — 받는 쪽이 이벤트마다 트리 판을 내보내기로 다시 읽음(적재 때만 API) |
| pc2 ollama 임베딩 | `QueryVectors` | kNN | API 는 아니지만 **판정 통과 때 0회**로(단계 3) |

적재 때 API 를 부르는 것은 허용(지시서 §4): Logstash 가 상품 색인 때 product-content 카드 API 로 이름·이미지·원산지·영양을 보강하는 것은 그대로 둔다.

## 3. 원천 연결표 (필드 → 소유 → 이벤트·백필 → ES)

| 검색 필드 | 소유 | 이벤트(토픽) | 백필 | ES | 상태 |
|---|---|---|---|---|---|
| 상품·판매 상태·대표 SKU·필터 옵션 | product | ProductVersionPublished·ProductSaleStateChanged(commerce.product.v1) | Kafka 재생(REINDEX.md) | products(name·saleState·filters·representativeSku) | 있음 |
| 이름·이미지·설명·원산지·영양·알레르기 | product-content | ProductContentPublished → Logstash 가 카드 API 보강 | 재생 | products | 있음 |
| 기본가 | pricing | PriceVersionEffective(commerce.pricing.v1) | 재생 | sku-prices → products.basePrice | 있음 |
| 표시 할인 | promotion | SkuDisplayDiscountChanged(commerce.sku-display-discount.v1, compact) | 재생 | sku-discounts | 있음 |
| 센터 취급 | mfc-inventory | SkuHandlingChanged(mfc.sku-handling.v1) | 재생 | sku-handlings → products.carriedMfcIds | 있음 |
| 순위 신호 | storefront | ProductRankingSignalsChanged | 재생 | products.rating·salesWindow | 있음 |
| 꼬리표·상품 벡터 | search-service | (뒤 작업 SemanticEnricher) | — | products.aiTags·semanticVector | 있음(505) |
| **카테고리 이름 경로·필터 패널** | product | CategoryChanged(treeVersion) | 트리 판 조회(적재 때) | **없음** — 새 사본 필요 | 만들 것 |
| **판매 가능 수량(A)** | mfc-inventory | **없음** — InventorySnapshotPublished 는 1시간·출하 판정 없음 | **없음** | **없음** | IV-11 요청 |
| LOW 임계값 | product-content 설정 | — | — | rag-query 가 같은 설정 값 | 설정 |

판매 가능 사본의 모양(제안, 단계 2 에서 확정): 문서 = 센터×SKU(`{mfcId}:{sku}`, 버전 = IV-11 버전) → 카드 조립 때 쪽 상품의 대표 SKU 로 한 번에 mget(N+1 없음). 여러 옵션 상품이 생기면 상품×센터 옵션 집합 완전성을 함께 본다(지시서 §7.2). 데이터가 없거나 오래되면 UNKNOWN(품절·0 을 만들지 않는다).

## 4. rag-query 로 옮길 기능·회귀 목록

| 기능 | 지금 코드 | 비고 |
|---|---|---|
| 검색어 정규화·초성 | SearchRules·Hangul | 초성은 임베딩 없는 경로 |
| 오타 교정·제안·0건 교정 | CorrectedSearch·QueryCorrector·TermDictionary(search-terms 읽기) | 사전 만들기(10분 작업)는 search-service 에 두고 읽기만 옮김 |
| 동의어 | ES 분석기(name_nori_search, 동의어 집합) | 질의만 같으면 그대로 — 관리는 search-service |
| 필터(같은 그룹 OR·그룹끼리 AND·`n:` 이름 키)·원산지·영양(설정 기준값)·알레르기 묻는 꼴 | SearchRules·FilterAttributes·LabelRules | 영양 기준값 `pmart.search.nutrition.*` 를 rag-query 설정으로도 |
| 가격 범위·onSale·includeNotCarried·mfcId | ProductSearch | onSale 은 sku-discounts 먼저 |
| 정렬 8(RELEVANCE·POPULAR·NEWEST·PRICE_ASC/DESC·RATING·REVIEW_COUNT·DISCOUNT_RATE) | ProductSearch·sortByDiscount(메모리) | 판정 신호와 표시 정렬 분리 |
| 커서·창 상한 1만·total | SearchRules.pageOf·MAX_WINDOW | kNN 후보 20 을 total 로 보지 않음 |
| 할인 덧씌우기(salePrice 등) | ProductSearch.withDiscounts | |
| 유사 상품(0건) | ProductSearch.similar | |
| 판매 가능·lowStockQty | ProductAvailability·ListAvailability | ES 사본으로(단계 2 뒤) |
| 검색 기록·최근 검색어 | SearchActivity·RecentSearches·PopularKeywords | **HMAC 키를 rag-query 도 받아야** — Vault 필드 추가(스냅샷 필요) |
| 응답 칸 | SearchResult(items·total·page·appliedSort·appliedFilters·correctedQuery·suggestedQuery·similarItems·asOf), SearchHit(이미지·가격·할인·카테고리·평점·가용·lowStockQty·영양·알레르기) | 계약 그대로(URL 유지, 게이트웨이 목적지만) |
| 관측 | pmart.search.es 지표·span | rag-query 에도 같은 이름으로(대시보드·경보) |

## 5. 평가셋 초안과 지금 방식 기준 결과

- 초안 `docs/rag/verification/2026-11-30/product-search-eval/questions-draft.json` — 35문항(조정용 dev 20 · 최종 final 15): 정확명·브랜드·상품군·속성·상황·오타·띄어쓰기·초성·결과 없음·필터·정렬·카테고리·원산지·영양·알레르기. **정답 기준은 세션 초안 — 사용자 검토 필요.**
- 기준 결과 `…/baseline-current.json`(2026-11-30 저녁, 공개 경로, MFC-BJG-01): 35/35 200, **중앙 369ms·최대 874ms**. 관찰(검토 전):
  - 초성(P14·F11)·카테고리 탐색(P18)·취급 필터(F13)는 52~79ms — 이미 kNN 이 빠지는 경로.
  - **상황 질문이 약함**: "혼술 안주"·"다이어트 밥"·"캠핑 고기" 0건, "비 오는 날 국물" 3건(떡볶이만), "아이 간식" 은 오징어류가 위 — 지금 kNN 기준(similarity 0.52)으로 벡터가 거의 보태지 않음. ES First 판정기는 이런 질문을 "부족"으로 보내 벡터를 쓰게 해야 한다.
  - "매운 라면"(P05) 1위 진라면 매운맛, "제로 콜라"(F05) 제로 상품 상위 — 지금도 맞는 편.
  - 판매 가능은 모든 결과에 실시간 API 로 붙어 있다(이 값이 ES 사본으로 바뀌어야 함).

## 6. 판정기 방향(단계 3 — 값은 평가셋으로)
- CPU 규칙: 정확·브랜드 일치, 검색어 핵심어(속성 포함)가 상위 N 개 이름·속성에 맞는 비율, 결과 수와 질의 종류(정확 하나 vs 상품군 탐색) 구분. 문서용 0.7·0.1·0.58 은 쓰지 않는다. aiTags 일치는 근거로 쓰되 법적 표시 칸(영양·알레르기)은 정본 필드로만.
- 부족이면: 같은 필터로 상품 kNN → RRF 또는 지금 점수 합산 중 평가셋으로 고름 → 중복 제거·관련성 확인. 임베딩 실패·지연이면 키워드 결과 유지.

## 6-2. 단계 2 — ES 사본 준비 (2026-11-30 밤, 사용자 "응 추천대로 시작해줘")
고객 검색 결과는 아직 바뀌지 않는다(단계 3 부터 읽는다). 둘 다 search-service 투영(주문 검색과 같은 틀 — 투영 전용 ES 계정 `pmart-search-projection`, `pmart.search.projection.enabled`).

| 사본 | 색인(별칭) | 원천·갱신 | 문서 | 백필·복구 |
|---|---|---|---|---|
| 판매 가능 | `sku-availability-v1`(`sku-availability`) | mfc-inventory `SkuAvailabilityChanged`(IV-11, mfc.inventory.v1, 바인딩 `availabilityEvents-in-0`) | 센터×SKU(`{mfcId}:{sku}`) — availableQty·shippableAvailableQty(null = 판정 불가 그대로)·handlingEnabled·productId, ES 외부 버전 = 사건 버전 | `POST /internal/search-backfills/availability {mfcIds}` → 내보내기 `GET /internal/availability-exports` 를 쪽마다(실행 기록 AVAILABILITY, 사건과 같이 돌아도 옛 값이 덮지 않음) |
| 카테고리·필터 패널 | `search-categories-v1`(`search-categories`) | product `CategoryChanged`(scope TREE, commerce.product.v1, 바인딩 `categoryEvents-in-0`) → **지금 발효 판** 트리 + 노드마다 패널을 적재 때 한 번 읽음 | 노드(id = categoryId) — name·path·pathNames·ancestorIds(최상위부터)·level·section·sortOrder·filterGroups(노드에 붙은 것만), ES 외부 버전 = 트리 판. 적재 뒤 옛 판 문서 지움 | `POST /internal/search-backfills/categories`(동기, 결과 판·노드·패널·지운 수) |

- 노출 여부(`exposed` — 상품 상태에 따라 사건 없이 바뀜)는 사본에 넣지 않았다. 단계 3 에서 필요하면 따로 정한다.
- 오래된 판매 가능 값의 기준은 두지 않는다(사용자 "추천대로" — 값이 없거나 null 이면 모름). 단계 3 에서 발행기 상태로 다시 본다.
- 권한(es-security.sh): 투영 역할에 `sku-availability*`·`search-categories*` 읽기·쓰기, 상품 검색 역할(`pmart_rag_product`)에 `search-categories*` 읽기(`sku-availability` 는 `sku-*` 로 이미 읽음). 색인 생성은 es-init(정의 파일마다).
- 시험: `AvailabilityProjectionIT`(사건 v6 뒤 내보내기 v4 가 덮지 않음·같은 토픽 다른 사건 무시·옛 사건 무시·두 쪽·다시 돌리면 0), `CategoryCopyIT`(다시 채우기 판 1 → TREE 판 2 가 없어진 노드 지움·NODE·다른 상품 사건 무시·옛 판 사건 무시). search-service 단위 54·통합 27.
- LAN 순서(사용자 확인 뒤): ① es-security(권한) ② mfc-inventory 배포 + `availability-publish-interval: PT30S` ③ search-service 배포 + LAN 설정(바인딩 2 개 — 옛 이미지는 모르는 이름이라 배포와 함께) + es-init ④ 백필 2 개 ⑤ 원천 대조(판매 가능 = `/internal/availability`, 카테고리 = `/categories/tree`).

## 7. 다음 단계와 정할 것
1. **사용자**: 평가셋 정답 기준 검토(초안 35).
2. **PC 3**: IV-11(판매 가능 이벤트·내보내기) — 회신 대기.
3. **단계 2**(PC 1): 카테고리 트리·필터 패널 ES 사본(CategoryChanged 소비), 판매 가능 사본 매핑·적재 틀(IV-11 오기 전엔 꺼 둠).
4. **ADR**: ADR-0088(상품 의미 검색 — 키워드+kNN 항상) 개정 + ADR-0103(질문 진입점) 범위 확장 = 새 ADR "상품 검색 rag-query 이전·ES First" — 단계 3 전에 초안·승인.
5. **Vault**: rag-query 에 검색자 HMAC 키(`pmart.search.searcher-hash-key` 와 같은 값) 추가 — 단계 3. 그때 infra 형식 맞추기와 스냅샷을 함께(메모리 — 사용자 "다음 스냅샷할때 말해줘").
