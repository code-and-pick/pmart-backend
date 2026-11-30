# 상품 검색 통합 ES First 전환 — 최종 보고 (2026-12-01)

- 작성: Claude(PC 1 백엔드 세션). 지시서 [`directive-2026-11-30-1826.md`](directive-2026-11-30-1826.md) §11 형식.
- 상태 구분: **구현 완료 · LAN 배포 완료 · 운영 확인 완료(게이트웨이·회원 기록·폰 앱 — 사용자 "폰앱 확인했고")**. 단, 아래 §8 의 미완료(관측 경보·인접 경로·옵션 완전성 배포 등)는 남아 있다 — 지시서 완료 조건 대비는 §8 표.
- 상세 기록: [README.md](README.md)(단계별), 측정 [`../../verification/2026-11-30/product-search-eval/`](../../verification/2026-11-30/product-search-eval/).

## 1. 변경 전후 구조와 실제 요청 경로

전(2026-11-30 낮):
```
앱 GET /api/v1/search/products → 게이트웨이 → search-service
   ES 요청 하나에 BM25 + kNN(검색어마다 pc2 ollama 임베딩)
   + 판매 가능: product-content 카드 API → mfc-inventory /internal/availability (요청마다)
   + 카테고리 경로·필터 패널: product-service API (5분 사본)
```
후(2026-11-30 23:30 KST 부터):
```
앱 GET /api/v1/search/products → 게이트웨이(라우트 rag-query-product-search) → rag-query-service
   ① 키워드(BM25)만 먼저 → ② 상품 판정기(CPU) → 충분: 그대로 응답(임베딩·kNN·LLM 0회)
                                         → 0건: 오타 교정 먼저 → 고친 검색어로 다시
                                         → 부족: 같은 거르기에 kNN 보충
   + 판매 가능: ES sku-availability(센터×SKU) + 센터 확인 신호(허용 지연 2분)
   + 카테고리 경로·필터 패널: ES search-categories
   (업무 API·업무 DB 조회 없음)
적재: mfc-inventory SkuAvailabilityChanged·SkuAvailabilityCheckpoint / product CategoryChanged
      → Kafka → search-service 투영 → ES  (+ 내보내기 API 백필)
그대로: /search/suggestions·/search/filters·/search/category-images·/me/recent-searches → search-service
```

## 2. 저장소별 커밋·계약·설정

| 저장소 | 커밋 | 내용 |
|---|---|---|
| pmart-backend | `9c3691cae` | mfc-inventory 0.53.0 IV-11 — `SkuAvailabilityChanged`(30초마다 바뀐 것만)·`GET /internal/availability-exports`, V35 |
| | `778feeb87` | search-service 0.16.0 — 사본 `sku-availability`·`search-categories`, 백필 API 2 |
| | `d03e602fc` | search-service 사본 읽기 스위치(3-1) |
| | `fc33f82f0` | rag-query 0.6.0 — 상품 검색 이전(`GET /search/products`, 같은 계약) |
| | `ab15297b3` | rag-query 판정기(ES First) |
| | `360205b84` | 오타 교정 먼저 · mfc-inventory 0.54.0 `SkuAvailabilityCheckpoint` · 최신성 |
| | `fd5b61e73` | 게이트웨이 시험 사본(라우트) |
| | (이번 커밋) | search-service 계약 0.17.0 "옮겨 감"(§5.3) · 옵션 완전성 · 확인 신호 지표 · 응답 시간 지표 · 시험 보강 |
| pmart-config | `03753a3`·`d4f629e`·`446df65`·`3e798a6`·`e153525`·`e770c20` | 발행 30초 · search 바인딩 · 사본 읽기 · rag-query 상품 설정(판정 5/0.6·허용 지연 2분·최근/인기 정책) · **게이트웨이 라우트** |
| Vault | `config/rag-query-service,lan` 판 4 | 상품 ES 계정 비밀번호 · 검색자 키(search-service 와 같은 값). 스냅샷 `pmart-vault-20261130-230849.snap` — 드라이브 업로드는 12-01 09:00(사용자) |
| ES 권한 | `es-security.sh` | 투영 계정: 사본 2 쓰기 / 상품 계정 `pmart-rag-product`: 상품·sku-*·카테고리 읽기, 검색 기록 쓰기 |

계약: mfc-inventory 0.54.0, search-service 0.17.0, rag-query-service 0.6.0, 사건 `SkuAvailabilityChanged.v1`·`SkuAvailabilityCheckpoint.v1`. ADR-0104(초안 — 승인 대기).

## 3. 필드별 원천 → 이벤트/백필 → ES

| 필드 | 원천 | 이벤트 | 백필 | ES |
|---|---|---|---|---|
| 상품·판매 상태·대표 SKU·필터 | product | ProductVersionPublished 등 | Kafka 재생 | products(기존) |
| 이름·이미지·영양·알레르기 | product-content | ProductContentPublished | 재생 | products(기존) |
| 기본가 / 할인 | pricing / promotion | PriceVersionEffective / SkuDisplayDiscountChanged | 재생 | products·sku-discounts(기존) |
| 센터 취급(목록 거르기) | mfc-inventory | SkuHandlingChanged | 재생 | products.carriedMfcIds(기존) |
| **판매 가능(출하 가능 몫)·N개 남음** | mfc-inventory | **SkuAvailabilityChanged**(새) | **availability-exports**(새) | **sku-availability**(새) |
| **판매 가능 최신성** | mfc-inventory | **SkuAvailabilityCheckpoint**(새, 30초) | — | sku-availability `{센터}:_checkpoint` |
| **카테고리 경로·필터 패널** | product | CategoryChanged(TREE) | **categories 다시 채우기**(새) | **search-categories**(새) |

**미연결**: 센터 없는 검색의 `asOf` 는 응답 시각 CURRENT — 상품·가격·할인 사본의 최신성 신호는 없다. 카테고리 노출 여부(`exposed`)는 사본에 없다.

## 4. 판정 규칙·평가셋·비교

- 규칙(`ProductSearchJudge`): 검색어 낱말이 상품명에 모두 있으면 "맞음". 충분 = 결과 있음·1위 맞음·상위 5 중 맞음 ≥ 0.6. 점수 차 안 봄, 꼬리표·설명 일치는 세지 않음. 문서용 값(0.7·0.1·0.58) 안 씀.
- 평가셋 35(조정 20·최종 15, **정답 기준은 세션 초안 — 사용자 검토 전**).
- 측정(LAN): 비율 0.4~1.0 결과 같음 → 0.6. 최종 적용 뒤 ES 종료 조정 10/18·최종 8/14, 초안 기대와 일치 12/15·11/12. 판정 대상 아님(초성·검색어 없음) 3.
- 전환 전 그림자 비교(판정 전): rag-query 와 search-service 결과·카드 칸 35/35 같음. 사본 읽기 켜기 전후 카드 465장 다름 0.
- 지연(캐시 찬 뒤): 두 서비스 중앙 약 40ms. 벡터 경로는 처음 보는 검색어의 임베딩 비용이 더해진다(측정 196~247ms).
- 모델 호출: ES 종료는 임베딩·kNN·LLM 0회(시험에서 ollama 호출 수로 확인). 상품 검색은 LLM 생성을 쓰지 않는다.

## 5. 백필·대조

- 판매 가능: 2,525건(센터 5 × SKU 505) — 첫 발행이 이미 같은 버전을 써서 백필 새로 쓴 것 0. mfc-inventory API 와 대조 **다름 0**, 판정 불가 0.
- 카테고리: 트리 판 13·노드 76·패널 76. product-service 와 대조 다름 0·남는 것 0, 패널 표본 5 다름 0.
- 재실행: 판매 가능 백필 다시 돌리면 쓴 것 0(외부 버전). 주문 백필은 다시 돌리지 않음.

## 6. "매운 라면" 실제 결과 (2026-12-01 00:20:33 KST, 게이트웨이, MFC-BJG-01, 필터 없음)

- 끝난 단계 `VECTOR:LOW_RATIO:1/4`(상위 4 중 상품명에 "매운"·"라면"이 모두 있는 것 1개 → 벡터 보충), 196ms, total 9, asOf = 센터 확인 시각 CURRENT.
- 상위: 1 오뚜기 진라면 매운맛 120g 5입 · 2 농심 너구리 120g 5입 · 3 농심 신라면 120g 5입 · 4~6·8 미미네 국물떡볶이(냉동, 묶음 포함) · 7 삼양라면 120g 5입 — 모두 AVAILABLE(너구리·삼양라면 "10개 남음").
- 관찰: 벡터 보충이 라면이 아닌 떡볶이를 섞는다(지금 kNN 기준 similarity 0.52 그대로 — 검색 품질 조정은 평가셋 검토 뒤 과제).

## 7. 시험

| 서비스 | 단위 | 통합 | 새 시험 |
|---|---|---|---|
| mfc-inventory | 72 | 56 | 발행기(조회 API 와 같은 값·그대로면 사건 없음·확인 신호 +1) |
| search-service | 59 | 27 | AvailabilityProjectionIT(순서·중복·백필 경합·확인 신호·지표), CategoryCopyIT(판 교체·옛 판 무시 — 부하 때 재전송 보강), CopyReadsTest |
| rag-query | 30 | 10 | ProductSearchJudgeTest, ProductSearchIT(사본에서만·업무 API 주소 닿지 않음·임베딩 호출 수·교정 먼저·최신성 3경우·옵션 완전성) |
| api-gateway | 41 | 14 | 라우트 변경 뒤 |

- 시험 효력: 옵션 완전성 시험은 이전 구현이면 SOLD_OUT 이 나와 실패한다. 판정 시험은 판정을 끄면(VECTOR_ALWAYS) 임베딩 호출이 생겨 실패할 것이다(코드상 — 실제로 꺼서 돌려 보지는 않음).
- 못 한 검증: 서비스 재시작 직후 "빈 캐시" 상태에서의 업무 API 호출 0회를 LAN 에서 계측하지는 않았다(시험에서 업무 API 주소를 닿지 않는 곳으로 두고 확인). 부하 시험 없음.

## 8. 지시서 §11 완료 조건 대비

| 조건 | 상태 |
|---|---|
| 앱 상품 검색이 rag-query 상품 경로에 도달 | ✅ 게이트웨이 헤더·폰 앱(사용자) |
| ES 키워드 먼저 + 상품용 판정 | ✅ |
| 충분 판정 때 임베딩·kNN·LLM 0회 | ✅ 시험·헤더 |
| 부족할 때만 벡터, 같은 거르기 | ✅ |
| 온라인 응답에 업무 API·DB 없음 | ✅ (상품 목록 경로). search-service 의 다른 경로는 해당 없음 |
| 센터·옵션 가용·카테고리 ES 데이터(이벤트·백필) | ✅ / 옵션 완전성은 대표 SKU 기준(이번 커밋, **배포 전 — Docker Hub 한도**) |
| 공개 접근·정렬·필터·교정·페이지·가격·할인·가용 유지 | ✅ 그림자 35/35·폰 앱 |
| 주문·문서 기능·권한 유지 | ✅ RAG 질문 경로 그대로(401·정상 응답) |
| 대조·장애·품질·호출 수·성능 결과 | ✅ 일부 — 부하·p95 대시보드·경보 없음 |
| 유효 설정·실제 앱→게이트웨이→서비스→ES 확인 | ✅ |
| 남은 우회 경로·미전환 영역 명시 | 아래 §9 |

## 9. 남은 것·미전환·되돌리기

남은 일(배포·결정):
1. **이번 커밋 배포**(옵션 완전성·확인 신호 지표·응답 시간 지표) — Docker Hub 한도가 풀린 뒤 search-service·rag-query 이미지.
2. **경보 규칙**(초안, `deploy/lan/monitoring/alert-rules.yml` 에 넣을 것 — 지금 그 파일에 다른 세션의 결제 경보 미커밋 변경이 있어 미룸):
   ```yaml
   - alert: SearchAvailabilityCheckpointStale
     expr: max by (mfcId) (pmart_search_availability_checkpoint_age_seconds) > 120
     for: 2m
     labels: { severity: warning }
     annotations:
       summary: "센터 {{ $labels.mfcId }} 판매 가능 확인 신호 2분 넘게 없음 — 상품 검색 판매 가능이 모두 '모름'"
   ```
   p50/p95: `pmart_search_product_request_seconds{exit}` — 버킷은 rag-query 설정 `management.metrics.distribution.slo.pmart.search.product.request` 에(배포 때).
3. **사용자 결정**: ① 평가셋 정답 검토 ② ADR-0104 승인 ③ search-service 옛 상품 검색 코드 정리 시점(추천: 1주 지켜본 뒤) ④ 인접 경로(추천: 자동완성·필터는 search-service 에 두고 사본만 읽게 — 이미 사본 읽기 켬, 옮기지 않음. 검색 결과 목록만 판정이 의미 있다) ⑤ 교정 사전 — "그릭요구르트↔그릭요거트" 같은 표기 차이는 동의어 규칙(MD 승인 흐름)으로(추천: 평가셋 검토 때 같이 목록화).
4. 검색 품질: 벡터 보충이 관련 없는 상품을 섞음("매운 라면"→떡볶이) — kNN 기준값은 지금 search-service 값 그대로.

미전환: 자동완성·필터·카테고리 이미지·최근 검색어(search-service), 상품 외 업무 영역(배송·결제 등 — 주문만 연결됨).

되돌리기: pmart-config 에서 게이트웨이 라우트 `rag-query-product-search` 를 지우고 게이트웨이 재시작 → search-service(그대로 떠 있음, 사본 읽기 켬). 사본 읽기까지 되돌리려면 `search-service-lan.yml` `copies.enabled: false` 재시작. 데이터(사본·이벤트)는 그대로 두어도 무해.
