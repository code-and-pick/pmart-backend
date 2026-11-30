# 새 상품 검색(ES First) — 바뀐 것 모음

- 만든 날: 2026-11-30 밤. 작성: Claude(PC 1 백엔드 세션). 사용자 "지금 변경한 사항을 new 상품 검색에 대한 파일로 새롭게 만들어줘".
- 이 폴더는 상품 검색을 rag-query 의 ES First 흐름으로 옮기는 일의 **현재 상태 정본**이다. 단계별 자세한 근거는 아래 링크.
- 고객 검색 결과는 **아직 바뀌지 않았다**. 지금까지는 ES 에 없던 데이터를 미리 채우는 단계(1·2)까지다. 실제 검색이 새 사본을 읽는 것은 단계 3 부터.

## 1. 결정 (사용자, 2026-11-30)

| 결정 | 내용 |
|---|---|
| (가) 이전 | 상품 검색(교정·동의어·정렬·필터·커서·유사 상품·검색 기록)을 search-service 에서 **rag-query 로** 옮긴다 |
| ES 계정 | 상품 검색 전용 `pmart-rag-product`(문서·주문 인덱스 권한 없음) |
| 검색 기록 | 쓰기는 rag-query 로. 동의어·사전 관리(승인 반영)는 search-service 그대로 |
| 판매 가능 원천 | IV-11 — "PC 3한테 요청하지말고 너가 바로 해" → PC 1 이 mfc-inventory 에 직접 구현, 방식 "추천대로"(30초마다 계산해 바뀐 것만) |
| 단계 2 | "응 추천대로 시작해줘" — mfc-inventory 배포·발행기 켜기 함께, 오래된 판매 가능 값의 기준은 지금 두지 않음(값이 없거나 null 이면 모름) |
| 평가셋 | 세션 초안 35문항 + 사용자 정답 검토(검토 대기) |

## 2. 단계별 상태

| 단계 | 내용 | 상태 |
|---|---|---|
| 1 | 요청 경로·의존 목록·원천 연결표·옮길 기능·평가셋 초안·지금 방식 기준 결과 | 끝 — [`../planning/2026-11-30-product-search-es-first-stage1.md`](../planning/2026-11-30-product-search-es-first-stage1.md) §1~§7 |
| IV-11 | mfc-inventory 판매 가능 수량 이벤트·내보내기 | **LAN 반영**(2026-11-30 20:31 KST) |
| 2 | search-service 판매 가능 사본·카테고리 사본 | **LAN 반영·대조 끝**(20:29~20:36 KST) — 같은 문서 §6-2 |
| 3-0 | ADR-0104 초안(0088 개정·0103 확장) | **초안** — 사용자 승인 대기(`docs/adr/0104-product-search-es-first-in-rag-query.md`) |
| 3-1 | search-service 가 먼저 사본 읽기(스위치 `pmart.search.copies.enabled`, 기본 꺼짐 — 판매 가능 = sku-availability, 카테고리·패널 = search-categories 한 번 조회) | **LAN 켬**(21:02 KST, 백엔드 `f21be8d0a` 이미지 `f311d0acc248`, pmart-config `d4f629e` — 임계값 10 사용자 "응"). 평가셋 35문항 켜기 전후 비교: 카드 465장 결과 순서·수·가용·N개 남음·카테고리 **다름 0**, 중앙 205→196ms |
| 3-2 | rag-query 상품 검색 `GET /search/products`(search-service 코드 20개 클래스를 패키지만 바꿔 옮김 — `com.pmart.ragquery.product`, 계약 0.6.0 같은 경로·응답, 스위치 `pmart.rag-query.products.enabled` 기본 꺼짐) | 코드·시험 끝(`ProductSearchIT` — 사본에서 판매 가능·카테고리, 할인·정렬·커서·onSale·0건 비슷한 상품, 토큰 없이). 지금은 search-service 와 같은 키워드+kNN — 판정기는 3-3 |
| 3-3~ | 판정기(부족할 때만 벡터)·LAN 그림자 비교·Vault 검색자 키·게이트웨이 전환 | 시작 전 |

## 3. 바뀐 것 — 코드

### 3-1. mfc-inventory-service 0.53.0 (IV-11) — 커밋 `9c3691cae`
- `AvailabilityPublisher`: 주기(`pmart.inventory.availability-publish-interval`, 비우면 끔 — LAN `PT30S`)마다 센터별 전 SKU 를 **`GET /internal/availability` 와 같은 계산**(`StockQueryService.availability`, 기준일 오늘)으로 구해, 마지막으로 낸 값(표 `sku_availability_publication`, Flyway V35)과 다를 때만 SKU 버전 +1 · `SkuAvailabilityChanged` 를 outbox 로(토픽 `mfc.inventory.v1`, 키 `mfcId:sku`). 센터 advisory lock.
- 내보내기 `GET /internal/availability-exports?mfcId=&after=&size=` — 마지막으로 낸 값 그대로(백필용).
- 계약: `contracts/events/SkuAvailabilityChanged.v1.json`, `contracts/openapi/mfc-inventory-service.yaml` 0.53.0.
- 같은 토픽의 기존 소비자 4곳(cdc-inventory·mfc-fulfillment·mfc-inbound·order)은 모르는 종류를 넘긴다 — 영향 없음 확인.

### 3-2. search-service 0.16.0 (단계 2) — 커밋 `778feeb87`
| 사본 | 색인(별칭) | 갱신 | 문서 | 채우기·복구 |
|---|---|---|---|---|
| 판매 가능 | `sku-availability-v1`(`sku-availability`) | `SkuAvailabilityChanged`(바인딩 `availabilityEvents-in-0`, 그룹 `search-service-availability-copy`) | 센터×SKU(`{mfcId}:{sku}`): availableQty·shippableAvailableQty(null = 판정 불가 그대로)·handlingEnabled·productId·version·changedAt. **ES 외부 버전 = 사건 버전**(옛 값이 덮지 않음) | `POST /internal/search-backfills/availability {mfcIds}`(실행 기록 AVAILABILITY) |
| 카테고리·필터 패널 | `search-categories-v1`(`search-categories`) | `CategoryChanged` scope TREE(바인딩 `categoryEvents-in-0`, 그룹 `search-service-category-copy`) → **지금 발효 판** 트리 + 노드별 패널을 적재 때 한 번 읽음 | 노드(id = categoryId): name·path·pathNames·ancestorIds(최상위부터)·level·section·sortOrder·filterGroups. ES 외부 버전 = 트리 판, 적재 뒤 옛 판 문서 지움 | `POST /internal/search-backfills/categories`(동기) |

- 공통 `CopyIndex`(별칭이 없으면 로컬·시험은 만들고, LAN 은 es-init 이 만든다).
- 노출 여부(`exposed`)는 상품 상태에 따라 이벤트 없이 바뀌므로 사본에 넣지 않았다.
- 계약 `contracts/openapi/search-service.yaml` 0.16.0(내부 관리 API 3+1개, BackfillRun.source 에 AVAILABILITY).

### 3-3. 시험
- mfc-inventory: 단위 72 · 통합 56 — `StockReservationFlowIT.availabilityPublisherEmitsOnlyChangedSkusWithTheSameValueAsTheQuery`(조회 API 와 같은 값·그대로면 사건 없음·예약 뒤 버전 2·내보내기).
- search-service: 단위 54 · 통합 27 — `AvailabilityProjectionIT`(사건 v6 뒤 내보내기 v4 가 덮지 않음·다른 재고 사건 무시·옛 사건 무시·다시 돌리면 0), `CategoryCopyIT`(판 1 → TREE 판 2 가 없어진 노드 지움·NODE·다른 상품 사건 무시·옛 판 사건 무시).

## 4. 바뀐 것 — LAN

| 무엇 | 값 |
|---|---|
| ES 권한(`deploy/lan/elastic/es-security.sh`, 20:27 실행) | `pmart_search_projection` 에 `sku-availability*`·`search-categories*` 읽기·쓰기, `pmart_rag_product` 에 `search-categories*` 읽기(`sku-availability` 는 `sku-*` 로 이미 읽음) |
| 색인(es-init-search, pc3) | `search-categories-v1`·`sku-availability-v1` + 별칭 생성(200) |
| pmart-config `03753a3` | `mfc-inventory-service-lan.yml` `availability-publish-interval: PT30S` / `search-service-lan.yml` 함수 `approvalEvents;orderSearchEvents;availabilityEvents;categoryEvents` + 바인딩 2 개 |
| 이미지(백엔드 `9081417eb`) | search-service `sha256:d6d5e7f07ba0…`(pc2, 기동 10.9초) · mfc-inventory-service `sha256:69cfd038335b…`(pc3, 기동 12.7초) — 둘 다 ERROR 0 |
| 첫 발행 | 센터 5 곳(BJG·BNG·CHC·MOKPO·SEJ) × SKU 505 = 2,525건. 다음 주기부터 바뀐 것만(두 번째 주기 0건) |
| 백필 | 판매 가능 `BF-257403c4…` DONE 30쪽·2,525건·새로 쓴 0(사건이 이미 같은 버전을 씀, 13초) / 카테고리 트리 판 13 · 노드 76 · 패널 76 · 지운 0 |

## 5. 원천 대조 (2026-11-30 20:36 KST)
- 판매 가능: ES 2,525 문서 = mfc-inventory `GET /internal/availability` 2,525건 — available·shippableAvailable·handlingEnabled **다름 0**, 판정 불가(null) 0.
- 카테고리: product-service 발효 판 13 노드 76 = 사본 76(이름·경로 다름 0, 남는 것 0, 사본 판 {13}), 필터 패널 표본 5개 다름 0.
- 기존 상품 검색("두부", MFC-BJG-01) 200 · 0.39초 — 그대로.
- 대조 스크립트: 세션 임시 폴더 `verify_stage2.py`(상품 검색 계정으로 ES 읽기, 원천 API 와 비교).

## 6. 남은 일 (단계 3 전)
1. **사용자**: 평가셋 정답 기준 검토 — `docs/rag/verification/2026-11-30/product-search-eval/questions-draft.json`(35문항).
2. **ADR 초안**: ADR-0088(상품 의미 검색 — 키워드+kNN 항상) 개정 + ADR-0103(질문 진입점) 범위 확장 = "상품 검색 rag-query 이전·ES First".
3. **Vault**: rag-query 에 검색자 HMAC 키(`pmart.search.searcher-hash-key` 와 같은 값) — 그때 스냅샷, 그 전에 공유 infra 사본 형식 맞추기(`es-search-infra-copy.sh`)를 먼저 말하고 함께.
4. 단계 3 에서 정할 것: 오래된 판매 가능 값의 기준(발행기 상태로), 노출 여부(`exposed`)가 필요한지, 판정기 값(평가셋으로).

## 7. 3-1 LAN 켜기 기록 (2026-11-30 21:00 KST)
- es-security: `pmart_search_service` 에 `search-categories*` 읽기.
- pmart-config `d4f629e` `search-service-lan.yml`: `pmart.search.copies.enabled: true`, `pmart.search.low-stock-threshold: 10`(product-content 와 같은 값 — 사용자 확인). 끄려면 `copies.enabled: false` 로 바꾸고 재시작.
- search-service 배포(pc2, 기동 11.0초, ERROR 0 — 시작 때 Eureka 하위 컨텍스트 경고 1줄은 다른 서비스에도 있는 기존 것).
- 비교(세션 임시 `copies_compare.py` — 공개 검색 경로, MFC-BJG-01): 켜기 전(API 경로) 35/35 200·중앙 205ms·최대 396ms → 켠 뒤 35/35·중앙 196ms·최대 411ms. 카드 465장(결과+유사 상품) 결과 순서·수 다름 0, availability 다름 0, lowStockQty 다름 0, categoryPath 다름 0.
- 업무 API 를 부르지 않는 것은 단위 시험(`CopyReadsTest` — product-content·패널 개별 조회 0회)으로 확인.

## 8. 3-2 rag-query 상품 검색 (2026-11-30 밤, 사용자 "상품검색부터 한다고했어")
- 옮긴 것(패키지만 바꾼 사본, 머리 주석에 출처): domain `Hangul·LabelRules·ListAvailability·SearchRules·SearchKeywords`, application `ProductSearch·CorrectedSearch·QueryCorrector·ProductAvailability·QueryVectors·SemanticProperties·SearchProperties·SearchActivity·RecentSearches·PopularKeywords·FilterAttributes`, infrastructure `CategoryTreeClient·SearchIndex·ContentAvailabilityClient·OllamaClient`. 컨트롤러는 새로(`ProductSearchController` — search-service `searchProducts` 와 같은 순서).
- rag-query 에서 바꾼 것: ① 스위치 `pmart.rag-query.products.enabled`(모든 상품 빈·경로) ② ES 계정 `pmart.rag-query.products.elasticsearch.*`(pmart-rag-product — Vault 비밀번호는 이미 있음) ③ 색인·동의어 집합을 만들지도 확인하지도 않음(`create-indices` 기본 false, 동의어 관리 권한 없음) ④ 사본 읽기 기본 켬(판매 가능·카테고리 — 업무 API 없음) ⑤ 시계 빈.
- 검색 동작 설정은 search-service 와 같은 키 `pmart.search.*`(영양 기준·교정·최근·인기·임계값). **검색자 키(`searcher-hash-key`)가 없으면 검색 기록을 남기지 않는다** — 그림자 비교 동안 기록이 두 번 쌓이지 않게 일부러 비워 둔다(전환 때 Vault 에 넣음).
- 계약: `rag-query-service.yaml` 0.6.0 — 경로는 search-service.yaml 과 같은 정의(스키마 참조), rag-query 코드 생성 켬(질문 검색 경로는 그대로 컨트롤러 직접).
- 시험: rag-query 단위 24·통합 9(새 `ProductSearchIT` — LAN 처럼 색인을 미리 만들고 search-service 정의 파일 그대로).
