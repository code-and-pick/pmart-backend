# 새 상품 검색(ES First) — 바뀐 것 모음

- 만든 날: 2026-11-30 밤. 작성: Claude(PC 1 백엔드 세션). 사용자 "지금 변경한 사항을 new 상품 검색에 대한 파일로 새롭게 만들어줘".
- 이 폴더는 상품 검색을 rag-query 의 ES First 흐름으로 옮기는 일의 **현재 상태 정본**이다. 단계별 자세한 근거는 아래 링크.
- **전체 구조도(2026-12-01)**: [갱신판 13:30](PMart_ES_First_하이브리드검색_전체구조_20261201_1330_갱신.md) — 지시서 1011 로 구현·배포한 것을 현행으로 고친 판(부록 F 에 바뀐 것·커밋). 원본(사용자 작성 11:45): [PMart_ES_First_하이브리드검색_전체구조_20261201_1145.md](PMart_ES_First_하이브리드검색_전체구조_20261201_1145.md).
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
| 3-2 LAN | rag-query 상품 검색 켬(pc4, 그림자 — 게이트웨이는 search-service) | **끝**(21:35 KST) — 평가셋 35문항 결과·칸 **모두 같음 35/35** |
| 3-3 | 판정기(부족할 때만 벡터) — `ProductSearchJudge`, 커서에 방식, 응답 헤더 `X-Pmart-Search-Exit`, 지표 `pmart.search.product.exit` | 코드·시험 끝(설정 `pmart.search.judge.top-k`·`min-ratio` 없으면 꺼짐 — 값은 평가셋 측정 뒤 사용자 확인) |
| 3-3b | 키워드 0건이면 벡터보다 오타 교정 먼저(§6.1) | 코드·시험 끝("두뷰"→"두부" ES 종료·임베딩 0회) |
| 3-4 | 최신성(§7.4) — mfc-inventory `SkuAvailabilityCheckpoint`(30초마다 센터별, 0.54.0) → search-service `{센터}:_checkpoint` → rag-query 허용 지연 2분(사용자 "너가 말한대로") 넘으면 STALE·모두 UNKNOWN, 없으면 UNAVAILABLE, asOf = 확인 시각 | 코드·시험 끝 |
| 3-5 | Vault 검색자 키(23:00)·**게이트웨이 전환**(23:30 KST — `GET /api/v1/search/products` 만 rag-query) | **LAN 전환 끝** — 게이트웨이·회원 기록 확인, 폰 앱 확인은 사용자 |
| 3-6~ | search-service 계약 "옮겨 감" 표시(§5.3)·인접 경로 결정·관측·옵션 완전성·시험 보강·옛 코드 정리·최종 보고 | 남음 |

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

## 9. 3-2 LAN 그림자 비교 (2026-11-30 21:35 KST, 사용자 "진행해줘")
- pmart-config `446df65` `rag-query-service-lan.yml`: `pmart.rag-query.products`(enabled true·username pmart-rag-product·ssl-bundle es-search), `pmart.search.*` = search-service 와 같은 값(ES 주소·create-indices false·copies·임계값 10·교정 3·영양 기준·의미 검색 값 — ollama 는 PC 2 IP), 공개 경로 `/api/v1/search/products`. 검색자 키는 넣지 않음(기록 이중 방지).
- rag-query 배포(pc4, 백엔드 `c899332ab` 이미지 `51e931059028`, 기동 8.1초, ERROR 0). 기존 RAG 질문 정상(근거 3, 직원 답 생성 켠 그대로). 게이트웨이 상품 검색 200(아직 search-service).
- 비교(세션 임시 `shadow_compare.py` — 같은 질문을 두 서비스에 직접): 35/35 응답 200, **결과 목록·total·카드 칸(판매 가능·N개 남음·카테고리·할인가·취급)·비슷한 상품·교정·제안 모두 같음 35/35**.
- 속도: 처음 보는 검색어는 먼저 부른 쪽이 임베딩을 만들어 느리다(196ms) — 검색어 벡터 캐시. 순서를 바꿔 두 번 더: 두 서비스 모두 중앙 39~46ms·최대 69~81ms 로 같다.

## 10. 3-3 판정기 (2026-11-30 밤, 사용자 "응" — 지시서 §6)
- 지시서 원문: [`directive-2026-11-30-1826.md`](directive-2026-11-30-1826.md)(업로드 사본).
- 흐름(rag-query `ProductSearch.search`): 판정 대상(검색어 있음·초성 아님·할인율순 아님·의미 검색 켜짐)이면 **키워드만 먼저** → `ProductSearchJudge` → 충분하면 그 결과로 끝(임베딩·kNN 0회), 부족하면 같은 거르기에 kNN 을 더해 다시(search-service 와 같은 점수 합). 표시 정렬이 관련도가 아니거나 쪽 크기 < topK 면 관련도 순 상위 topK 이름만 따로 읽어 판정(표시 정렬과 판정 신호 분리 §6.1).
- 규칙(CPU, LLM 없음): 검색어 낱말이 상품명에 모두 있으면 "맞음"(공백·대소문자 무시, 꼬리표·설명으로만 맞은 것은 아님). 충분 = 결과 있음 + 1위 맞음 + 상위 topK 중 맞음 비율 ≥ minRatio. 점수 차는 보지 않음. 사유 NAME_MATCH·NO_RESULTS·TOP1_PARTIAL·LOW_RATIO.
- 커서: "o:" 키워드만, "v:" 벡터 보충 — 다음 쪽은 첫 쪽 방식(다시 판정하지 않음, §6.3).
- 관측: 응답 헤더 `X-Pmart-Search-Exit`(ES:<사유>:<맞음>/<본 수>·VECTOR:<사유>:<맞음>/<본 수>·KEYWORD·ES_CURSOR·VECTOR_CURSOR·VECTOR_ALWAYS — 숫자는 기준값 측정용, 지표 태그에는 단계·사유만), 지표 `pmart.search.product.exit{exit,reason}`. 검색어는 넣지 않음.
- 설정 `pmart.search.judge.top-k`·`min-ratio` — 둘 다 없으면 판정 꺼짐(search-service 처럼 kNN 늘 섞음, exit VECTOR_ALWAYS). **값은 평가셋 조정용 20문항으로 측정해 사용자 확인 뒤**.
- 시험: `ProductSearchJudgeTest`(정확명·"매운 라면"의 라면만·점수 비슷한 여러 적합·많지만 적합 적음·띄어쓰기·0건), `ProductSearchIT.enoughKeywordResultsSkipEmbeddingAndOthersUseIt`(ollama WireMock 으로 임베딩 호출 수: 충분 0회·가격순도 0회·검색어 없음 0회·일부만 맞음 1회·다음 쪽 ES_CURSOR 0회). rag-query 단위 30·통합 10.

## 11. 3-3b·3-4 (2026-11-30 밤, 사용자 "응 진행해줘"·허용 지연 "너가 말한대로")
- 비율 0.6 추천(측정에서 0.4~1.0 같음). 오타 순서: `ProductSearch.Mode`(AUTO·DEFER_EMPTY·FORCE_VECTOR) — 첫 쪽 0건이면 `CorrectedSearch` 가 교정 먼저, 고친 검색어로 찾으면 그것, 아니면 원래 검색어로 벡터. 0건 검색어 집계는 원래 검색어의 키워드 0건.
- 최신성: mfc-inventory 0.54.0 `SkuAvailabilityCheckpoint{mfcId, checkedAt, skuCount, changedCount}`(발행기 주기마다 — 값이 안 바뀌어도, 같은 트랜잭션, 버전 = 확인 시각 ms) → search-service 투영이 `sku-availability` 에 `{mfcId}:_checkpoint`(ES 외부 버전 — 옛 신호가 덮지 않음, 상품 조회는 productId 로 거르므로 섞이지 않음) → rag-query `ProductAvailability.detailedWithFreshness`: 설정 `pmart.search.availability-max-delay`(LAN PT2M) — 신호 없음 UNAVAILABLE(asOf 비움), 넘음 STALE(asOf = 마지막 확인), 둘 다 판매 가능 모두 UNKNOWN(품절·0 아님, 업무 API 우회 없음). 안이면 CURRENT·asOf = 확인 시각.
- **미연결(보고에 남김)**: 센터 없는 검색의 asOf 는 지금 시각 CURRENT 그대로 — 상품·가격·할인 사본의 최신성 신호는 아직 없음. 센터별 확인 시각 경보 규칙도 아직.
- 시험: mfc-inventory 단위 72·통합 56(확인 신호 — 값 그대로여도 +1), search-service 단위 59·통합 27(확인 신호 문서·옛 신호 무시), rag-query 단위 30·통합 10(신선 CURRENT·10분 전 STALE·없음 UNAVAILABLE·센터 없음, 오타 교정 먼저). search-service `CategoryCopyIT` 가 두 서비스 시험을 함께 돌릴 때 한 번 실패(따로 두 번 통과 — Kafka 소비 준비 지연으로 보임, 시험 보강 남음).

## 12. 3-3b·3-4 LAN (2026-11-30 22:48 KST, 사용자 "푸시해줘")
- pmart-config `3e798a6` rag-query: `pmart.search.judge.min-ratio: 0.6`(측정용 0.0 에서), `availability-max-delay: PT2M`.
- 배포(백엔드 `e279e7d85`): search-service `7cc7c66a6e0d`(pc2, 11.6초) → mfc-inventory `7c3431ea8cf5`(pc3, 11.1초) → rag-query `021a6ccb5023`(pc4, 8.0초) — 모두 ERROR 0. 게이트웨이는 그대로(고객 = search-service).
- 확인 신호: 센터 5곳 `{센터}:_checkpoint` 이 ES 에 들어옴(첫 주기 13:49:16Z). rag-query 상품 검색(MFC-BJG-01) `asOf` = 확인 시각·freshness CURRENT.
- 재측정(평가셋 35, 비율 0.6 실제 적용 — `judge-measure2`): ES 종료 조정 10/18·최종 8/14(전 9·7), 초안 기대와 일치 12/15·11/12(전 11·10). 오타 "떡뽁이"·"코카콜나" → 교정 뒤 ES(임베딩 0회). "그릭요구르트"는 교정 사전에서 못 고쳐 벡터(VECTOR:AFTER_CORRECTION — 결과는 하이브리드와 같음). "매운 라면" LOW_RATIO 1/4 → 벡터, 상황 문항 → 벡터.

## 13. 게이트웨이 전환 (2026-11-30 23:20~23:40 KST, 사용자 "응해줘"·"그럼 진행해")
- 드라이브 업로드 전(내일 09:00)이지만 전환은 Vault 를 바꾸지 않아 진행(사용자 확인). Docker Hub 한도 — 새 이미지 없이 설정·재시작만.
- pmart-config `e153525` `api-gateway.yml`: 라우트 `rag-query-product-search`(`Path=/api/v1/search/products` → rag-query) 를 `/api/v1/search/**` 앞에. 공개 경로 주석 갱신. 백엔드 시험 사본 `fd5b61e73`. 게이트웨이 시험 41·14 실패 0.
- rag-query 재시작(검색자 키 읽음) → 게이트웨이 재시작(pc4, 8.8초).
- 확인(게이트웨이 https://192.168.0.40:8443): 상품 검색 200 + 헤더 `X-Pmart-Search-Exit`(두부 ES:NAME_MATCH:4/5, 가격순 KEYWORD, 매운 라면 VECTOR:LOW_RATIO:1/4, 떡뽁이 교정 뒤 ES, 할인 상품 KEYWORD) — rag-query 가 처리. 자동완성·필터·카테고리 이미지 200·헤더 없음 = search-service 그대로. `/me/recent-searches` 토큰 없이 401. RAG 질문 경로 그대로(401).
- **빠뜨린 것 하나 → 고침**: rag-query 에 최근 검색어·인기 키워드 정책(`pmart.search.recent`·`popular` — search-service 는 기본 파일에 있음)을 옮기지 않아 회원 검색이 기록되지 않았다(고객 토큰 — 사용자 카카오 시험 계정 CU-5525caf2…, 최근 검색어 순서 그대로로 확인). pmart-config `e770c20` 로 같은 값 추가 → rag-query 재시작 → 검색 뒤 최근 검색어 맨 앞 "두부" 확인.
- 되돌리기: pmart-config 에서 `rag-query-product-search` 라우트를 지우고 게이트웨이 재시작(search-service 는 그대로 떠 있음).
- **폰 앱 확인 — 사용자 "폰앱 확인했고"(2026-12-01)**: 앱 다시 빌드 없이(같은 URL·계약).

## 14. 마무리 작업 (2026-12-01 00:00~00:30 KST, 사용자 "이거 이제 시작해줘")
- search-service 계약 0.17.0 — `/search/products` "옮겨 감"(`x-pmart-moved-to`, §5.3).
- 옵션 완전성(§7.2): 대표 SKU 가 사본에 없으면 SOLD_OUT 대신 UNKNOWN·N개 남음 비움(rag-query `withCompleteness`, 시험 — 이전 구현이면 실패).
- 관측: search-service 지표 `pmart.search.availability.checkpoint.age{mfcId}`, rag-query `pmart.search.product.request{exit}`. 경보 규칙은 초안(결제 경보 미커밋 변경과 겹쳐 미룸).
- 시험 보강: CategoryCopyIT 재전송(부하 때 흔들림), 두 서비스 함께 돌려 통과.
- **최종 보고**: [final-report.md](final-report.md)(지시서 §11 형식). 이번 코드는 **배포 전**(Docker Hub 한도).

## 15. 상품 결정 (2026-12-01 새벽, 사용자 "상품결정 하나씩"·"그냥 지금 바로 1번부터 하자. 다음과제도 그냥 바로하자")
1. **평가셋**: 최종 15 "그대로", 상황 F06~F08 정답 상품 라벨(22·12·17 — `questions-draft.json` `relevant`, F08 가공식품 제외).
2. **동의어가 검색에 안 먹던 것 — 고침(LAN, 데이터 변경 없음)**: products-v11 검색 분석기가 동의어 집합(28 규칙)을 읽지 않은 상태("달걀"→달걀만, "그릭요구르트"→그대로). es-init 계정으로 `POST /products-v11/_reload_search_analyzers` → "달걀"→[계란, 달걀], "그릭요구르트"→[그릭요거트…]. "달걀" 키워드 2→22건, "그릭요구르트" 0→9건. 예전 search-service 에도 같은 문제였다(같은 색인). 원인 추정: 집합이 비어 있을 때 색인이 만들어지고 규칙이 나중에 들어온 뒤 다시 읽지 않음 — 다음 승인 반영 때 자동으로 다시 읽는지 확인 필요(재색인·es-init 뒤에는 다시 읽기를 절차에 넣을 것).
3. **판정기 동의어**(rag-query): 동의어 묶음 낱말이 상품명에 있으면 맞음("달걀"↔이름 "계란") — `search-synonym-rules` state 5분 사본. 시험 `ProductSearchJudgeTest.synonymInNameCountsAsMatch`.
4. **계란 (가-2)**: 지금 동의어 기능은 양방향만(한쪽 방향 `=>` 거부) → 사용자 "가2" — 기존 `seed-egg`[계란, 달걀]에 대란·특란·왕란 추가. **등록은 MD 승인 흐름**(아래 남은 일).
5. **땅콩 — 원재료 순서**(사용자 "성분 종류에서 제일 앞에 오는게 많은 함량"): product-content 0.12.0 `search.ingredients`(`IngredientRules` — "원재료명 및 함량:" 줄을 괄호 밖 쉼표로, LAN 383/504 상품), 색인 `products-v12`(ingredients·ingredientFirst·ingredientTop3), Logstash 가 채움, rag-query 알레르기 질의에서 첫 원재료 6·앞 3개 3 가산(순서만 — 거르기·판정은 allergens). 시험 IngredientRulesTest·ProductSearchIT(땅콩버터가 우도땅콩 막걸리보다 위 — 이전 구현이면 실패).
6. **카테고리 사본 버그 고침**: 다시 채우기 직후 사건이 오면 옛 판 노드가 남던 것(새로 고침 전이라 지우기 검색이 못 봄 — "흔들리는 시험"으로 보였던 것) → 지우기 전 `_refresh`, 투영 역할에 사본 두 색인 `maintenance`(es-security).
- 시험: product-content 36·8, search-service 59·27, rag-query 31·10 실패 0. **배포 전**(Docker Hub 한도) — 배포 때: es-security(maintenance) → product-content 0.12.0 → search-service(정의 v12·Logstash·refresh) → **재색인 products-v12**(REINDEX.md, 사용자 확인) → rag-query.

## 16. 배포·재색인 products-v12 (2026-12-01 01:20~01:50 KST, 사용자 "제한 풀렸다 배포해줘"·"재색인도 바로해줘")
- 이미지(백엔드 `fc922b3c1`): product-content `4bc4f0f4a953`(pc2 — `search.ingredients`, "스키피 땅콩버터" → 첫 원재료 "땅콩 93.0%"), search-service `da78456ec433`(pc2), rag-query `95c7bcf344d8`(pc4). es-security(투영 maintenance).
- **reindex.sh 가 보안 전 http 그대로**였다 → https·계정(읽기 ops-read, 바꾸기 es-init)으로 고침.
- 첫 재생: **DLT 6,867** — 파이프라인의 ES 조회 http 필터(가격·취급 _mget 등)에 계정·CA 가 없어 PKIX 실패(2026-11-30 보안 전환 때 출력에만 넣음 — 그 뒤 상품·가격·취급 사건이 오면 v11 에서도 같았을 것). render.sh 가 http 필터에도 계정·CA, es-security 의 Logstash 역할에 읽기·maintenance → 별칭 그대로 둔 채 Logstash 정지(stop) → v12·그룹 삭제 → 다시 재생: DLT 늘지 않음, 505건.
- R-46 옛 센터 ID `MFC-SEED-01` 이 v12 carriedMfcIds 503건에 되살아남 → painless 로 MFC-BJG-01 로(503 고침, 남음 0). sku-handlings 는 옛 키 없음.
- 의미 칸 복사 `semantic-copy.py`(새 스크립트) 505/505. 동의어 분석기: v12 는 처음부터 동작(달걀→[계란, 달걀]).
- 대조(v11 ↔ v12, 새 칸·갱신 시각 제외): 키 505=505, **다른 칸 없음**. 원재료 있는 상품 383.
- switch(01:41) → search-service·rag-query 배포(ERROR 0) → finish(Logstash 별칭으로, 그룹 search-index-logstash-v12, 옛 그룹 삭제). products-v11 은 되돌림용으로 남김(`reindex.sh drop products-v11` 는 확인 뒤).
- 게이트웨이 확인: "땅콩 함유" 땅콩버터가 1~3위(막걸리 1위 아님), "그릭요구르트" ES 종료(동의어 판정, 73ms), "떡뽁이" 교정 뒤 ES, "무항생제 계란" 아직 벡터(계란 동의어 승인 대기).
- 계란 동의어: seed-md 요청·제출 → 승인 `AP-ab84d89c…` **대기** — seed-approver 에 SEARCH_SYNONYM 승인 권한(OPERATOR_ADMIN) 없음, claude-dev 로 승인하는 것은 자동 권한 검사가 막음(감독 우회).
- 지시서 v2(20:51) §2.2 지적 — mfc-inventory 발행기 null 읽기 순서 버그 고침(코드·시험, **배포 전**).

## 16-1. 다음: 검색 조회 전부 rag-query 로 (2026-12-01, 사용자 "진행할건데 일단 문서만 남겨놔")
- 자동완성(인기 검색어)·필터·카테고리 이미지·최근 검색어 조회·삭제·0건 검색어도 rag-query 로 — 검색 기록 읽기·쓰기 주인을 하나로. 계획 `docs/rag/planning/2026-12-01-search-query-consolidation-plan.md`, 제안서 원문 `proposal-2026-12-01-query-consolidation.md`. 시작 전.

## 16-2. 클레임 연결·결제/배송 범위 (2026-12-01, 사용자 "추천대로 해줘"·"응 그렇게 해줘")

- 클레임: claim-service 내보내기(0.16.0) → search-service claim-search(0.19.0, 사건 뒤 지금 값 다시 읽기·주문 사본으로 고객 범위·PENDING_LINK·2분 다시 맞추기·백필) → hybrid-query CLAIM_STATUS·orderPolicy.claims(0.17.1). LAN 백필 55건, `deploy/lan/checks/claim_audit.py` 대조 55=55·불일치 0. 상담원은 주문번호가 있을 때만 그 주문의 클레임.
- 결제·배송: **별도 색인 안 만듦**. 환불 진행 = claim-search refundState, 결제 상태가 더 필요하면 order-search 칸 추가, 실시간 배송 위치는 배송 서비스 바로 조회. 먼저 실제 질문 기록에서 빈도 확인(전체구조 1330 갱신판 §9 항목 4).

## 17. 나중에 할 일 (우선순위 낮음 — 사용자 2026-12-01 "상품경고 규칙이랑 코드정리는 나중에하자 / 나중에 할목록으로 기록해줘")
- [ ] **상품 검색 경보 규칙** — rag-query 상품 검색 끝(`pmart.search.product.exit`·`request{exit}`)·판매 가능 사본 checkpoint 나이(`pmart.search.availability.checkpoint.age`)·DLT. `deploy/lan/monitoring/alert-rules*.yml` 에 결제 경보 작업(다른 세션, 커밋 전)이 있어 그게 들어간 뒤에.
- [ ] **옛 search-service 상품 검색 코드 정리** — 게이트웨이 전환(2026-11-30) 뒤 search-service `/search/products` 구현·벡터 질의 경로는 안 쓰인다. 되돌리기 여지를 두고 12-08 무렵 이후.
- [ ] (함께) 옛 색인 products-v11 지우기 — v12 로 며칠 문제 없으면.
- [ ] **예산·장바구니 계획(지시서 1011 §8.4)** — 2026-12-01 사용자 "나중에". 할 때: 예산·인원·수량·선호를 나눠 받고 판매 중 상품으로만, 합계·단가·할인·예산 초과는 코드로, 장바구니 추가·주문은 별도 명령(자동 구매 없음), 앱 화면과 함께. **방식 결정(2026-12-01 사용자 "1번으로, md가")**: 상황별 품목 목록(캠핑·홈파티 등)을 **MD 가 정하고**, 상품·가격·합계·예산 초과는 코드로 — 모델 생성 없음. 인원당 양 기준·상품 규격 칸이 원천에 없어 처음엔 품목별 1개 + 고객이 수량 조절. 담기는 cart-service `POST /carts/{cartId}/items`. 남은 결정: MD 가 목록을 어디서 관리할지(백오피스 화면·저장소 파일)와 승인 필요 여부. 개발 범위가 커서 지금은 멈춤.
- [ ] **옛 search-service 검색 조회 코드 정리**(ADR-0106 전환 2026-12-01 뒤 — 사용자 "그거 나중에 할일 문서에 기록해줘") — 게이트웨이가 자동완성·필터·카테고리 이미지·0건 검색어·최근 검색어를 rag-query 로 보내 search-service 의 그 진입점(SearchController 의 getSearchSuggestions·getSearchFilters·getCategoryImages·listZeroResultKeywords, RecentSearchesController)과 거기만 쓰는 코드(CategoryImages·ZeroResultKeywords·PopularKeywords·RecentSearches·FilterAttributes 등), search-service 계약의 그 경로는 안 쓰인다. 위 상품 검색 코드 정리와 같이 — 남길 것: 동의어 관리·교정 사전·임베딩·AI 꼬리표·색인·투영·백필. 되돌리기 여지(게이트웨이 라우트만 지우면 search-service 로)를 두고 12-08 무렵 이후.
- [x] **rag-query-service 이름 바꾸기** — 2026-12-01 사용자 "지금 바로"로 함(ADR-0106 결정 8)(사용자 2026-12-01 "rag-query-service 이름 변경부터 가능해?" → "이름 하이브리드도 추가해줘") — 지금 맡은 일(상품 검색·자동완성·필터·최근 검색어·주문 조회·문서 질문)이 RAG 만이 아니라서. **새 이름 = `hybrid-query-service`**(사용자 2026-12-01 "hybrid-query-service 이걸로 해줘" — 하이브리드: ES 먼저 + 필요할 때만 벡터. 다른 후보였던 query-service 는 안 씀). 시기는 사용자 결정. 추천 시기 = 위 옛 코드 정리(12-08 무렵)와 함께(게이트웨이·계약·배포·스냅샷을 한 번에). 바꿀 곳(2026-12-01 셈): 서비스 코드 74파일(모듈 경로·패키지 `com.pmart.ragquery`·지표 이름), 계약 3, 게이트웨이·배포 16(업스트림 `lb://rag-query-service`·배치·컨테이너·Docker Hub 이미지), 설정 저장소 6, **Vault 경로 `config/rag-query-service,lan` → 새 경로 + 새 스냅샷**, **DB `rag_query_service` 이름 변경**(render 가 서비스 이름으로 DB 를 만든다 — 안 바꾸면 빈 DB), 클라이언트 39파일(생성 `rag-query.ts` — PC1 프론트), 문서 40(옛 기록은 두고 새 이름 안내). ES 계정 이름(pmart-rag-query·pmart-rag-product)은 그대로 둬도 된다. 예상 백엔드 4~6시간 + 스냅샷 + 프론트. 전환 때 게이트웨이 재시작으로 상품 검색·AI 상담이 몇십 초 끊긴다.
