# ADR-0104 상품 검색을 rag-query 의 ES First 흐름으로 옮긴다 (ADR-0088 개정·ADR-0103 확장)

- 상태: **승인** (사용자 2026-12-01 "ADR-0104·0105 승인은 이미 했잖아" — 상품 검색 전환·게이트웨이 전환을 사용자가 진행시킨 것이 승인. 2026-11-30 초안). ADR-0088 을 고치고 ADR-0103 을 넓힌다(두 ADR 머리에 표시)
- **ADR-0106 이 넓힘**(2026-12-01 승인): 아래 "남은 것"의 인접 경로(`/search/suggestions`·`/search/filters`·`/me/recent-searches`)와 카테고리 이미지·0건 검색어도 rag-query 로 — 조회는 rag-query, 데이터 만들기는 search-service.
- 근거:
  - 사용자 업로드 지시서 "PMart 상품 검색을 통합 ES First RAG 흐름으로 전환하는 작업 지시서"(2026-11-30 18:26).
  - 사용자 2026-11-30 "(가)로 옮기자" — 상품 검색(교정·동의어·정렬·필터·커서·유사 상품·검색 기록 포함)을 rag-query 로. 상품 검색 전용 ES 계정, 검색 기록 쓰기는 rag-query, 동의어·사전 관리는 search-service, 평가셋 = 세션 초안 + 사용자 검토("추천으로 해줘").
  - 사용자 "PC 3한테 요청하지말고 너가 바로 해"·"추천대로"(IV-11), "응 추천대로 시작해줘"(단계 2), "진행해줘"(단계 3 순서 — ADR 초안·search-service 가 먼저 사본 읽기).
- 관련: ADR-0088(상품 의미 검색 — 이 ADR 이 고친다), ADR-0103(업무 투영·통합 질문 진입점 — 이 ADR 이 상품까지 넓힌다), ADR-0073(동의어·오타), ADR-0031·0038(검색 ES·Logstash), ADR-0002(재고 단일 쓰기 주체).
- 정리 문서: `docs/rag/product-search-es-first/README.md`(현재 상태), 단계 1 `docs/rag/planning/2026-11-30-product-search-es-first-stage1.md`.

## 배경
- 지금 상품 검색(search-service)은 요청마다 ES 하나에 **키워드(BM25) + kNN 을 항상 함께** 보낸다(ADR-0088 결정 5) — 검색어마다 pc2 ollama 임베딩(최대 1.5초 제한)을 부른다.
- 결과 카드의 판매 가능은 요청마다 product-content 카드 API → mfc-inventory `/internal/availability` 를, 카테고리 경로·필터 패널은 product-service API(5분 사본)를 부른다. **온라인 질문은 업무 조회 API 를 부르지 않는다**는 ES First 원칙(ADR-0103)과 어긋난다.
- 문서·주문 질문은 이미 rag-query 의 ES First 흐름(BM25 → 판정기 → 부족할 때만 벡터)이다. 상품만 따로 다른 흐름이다.

## 결정

### 1. 상품 검색은 rag-query 로 옮긴다
- 공개 URL·계약은 그대로(`GET /api/v1/search/products` 등) — 게이트웨이 목적지만 바꾼다. 되돌리기는 게이트웨이 설정 한 줄.
- 옮기는 것: 검색어 정규화·초성, 오타 교정·제안·0건 교정(사전 **읽기**), 필터(같은 그룹 OR·그룹끼리 AND·원산지·영양·알레르기), 가격·할인·취급 거르기, 정렬 8 가지, 커서·창 상한, 할인 덧씌우기, 유사 상품, 판매 가능, 검색 기록·최근 검색어 쓰기, 관측 지표(같은 이름).
- search-service 에 남는 것: 상품 색인 적재 보조(꼬리표·벡터 뒤 작업 — ADR-0088 결정 3·4·6), 오타 사전 만들기, 동의어 규칙 관리(승인 반영), 업무 투영(ADR-0103)과 그 사본들.

### 2. ADR-0088 결정 5 를 바꾼다 — 벡터는 "항상"이 아니라 "부족할 때만"
- 키워드 결과를 먼저 CPU 판정기로 본다(정확·브랜드 일치, 핵심어가 상위 결과 이름·속성에 맞는 비율, 결과 수와 질의 종류). **충분하면 임베딩을 부르지 않는다.**
- 부족하면 같은 필터로 상품 kNN 을 더한다(합치는 방법 = RRF 또는 점수 합 — 평가셋으로 고른다). 임베딩 실패·지연이면 키워드 결과를 그대로 낸다.
- 판정 값은 문서용 값(0.7·0.1·0.58)을 쓰지 않고 **상품 평가셋**(`docs/rag/verification/2026-11-30/product-search-eval/` — 조정 20·최종 15)으로 정한다. 법적 표시 칸(영양·알레르기)은 꼬리표가 아니라 정본 필드로만 판단한다.
- 꼬리표·상품 벡터를 만드는 방법(ADR-0088 결정 1~4·6·7)은 그대로.

### 3. 검색할 때 업무 API 대신 ES 사본을 읽는다
| 값 | 사본(쓰는 곳) | 원천·갱신 |
|---|---|---|
| 판매 가능·"N개 남음" | `sku-availability`(search-service 투영) | mfc-inventory `SkuAvailabilityChanged`(IV-11, 30초마다 바뀐 것만) + 내보내기 백필 |
| 카테고리 경로·필터 패널 | `search-categories`(search-service 투영) | product `CategoryChanged`(TREE) → 발효 판 적재 + 다시 채우기 API |
- 판정 규칙은 product-content 와 같다(출하 가능 몫, 임계값 이하 LOW, 취급 OFF·판정 불가는 UNKNOWN — 품절이라고 하지 않는다). 임계값은 product-content 의 `low-stock-threshold` 와 같은 값을 검색 쪽 설정에도 둔다.
- 적재 때 API 를 부르는 것(Logstash 카드 보강, 카테고리 판 적재)은 허용한다.
- 옮기기 전에 **search-service 가 먼저 사본을 읽게** 하고(스위치 `pmart.search.copies.enabled`, 기본 꺼짐) 지금 결과와 같은지 확인한 뒤 그 코드를 옮긴다.

### 4. 계정·비밀
- rag-query 는 상품 검색에 **전용 ES 계정 `pmart-rag-product`**(상품·sku-*·카테고리 사본·동의어·사전 읽기, 검색 기록 쓰기 — 문서·주문 인덱스 없음)를 쓴다. 공개 검색이라 주문·문서 권한을 섞지 않는다.
- 검색 기록의 검색자 HMAC 키(`pmart.search.searcher-hash-key`)는 같은 값을 rag-query 도 받는다(Vault — 넣은 뒤 스냅샷).

### 5. 옮기는 순서와 되돌리기
1. search-service 사본 읽기(스위치) → LAN 에서 켜고 기준 결과와 비교.
2. rag-query 상품 분기 구현(계약 그대로) → **그림자 비교**(같은 질문을 두 서비스에, 평가셋 + 지금 기준 결과).
3. Vault 키·스냅샷 → 게이트웨이 목적지 전환 → 지켜본 뒤 search-service 의 옮긴 코드 정리.
- 어느 단계든 게이트웨이·스위치를 되돌리면 지금 방식으로 돌아간다.

## 결과
- 쉬운 상품 검색은 임베딩 없이 끝나 빨라지고 pc2 ollama 부하가 준다. 검색 요청이 product-content·mfc-inventory·product-service 를 부르지 않는다.
- 판매 가능은 최대 한 발행 주기(30초) + 소비 지연만큼 늦을 수 있다. 오래된 값의 기준(발행기가 멈춘 경우)은 단계 3 에서 정한다.
- 카테고리 노출 여부(`exposed`)는 사본에 없다 — 검색 결과에 필요하면 따로 정한다.
- search-service 와 rag-query 두 곳에 상품 검색 코드가 잠시 함께 있다(전환·정리 전까지).

## 정할 것 (단계 3 중)
- 판정기 값·kNN 합치는 방법(평가셋), 오래된 판매 가능 기준, `exposed` 필요 여부, 인접 경로(`/search/suggestions`·`/search/filters`·`/me/recent-searches`)도 옮길지.
