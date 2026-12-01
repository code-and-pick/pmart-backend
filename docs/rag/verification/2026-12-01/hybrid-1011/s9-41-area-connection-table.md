# 지시서 1011 §9 — 41개 데이터 영역 연결표(2026-12-01 갱신, PC 1 백엔드)

**이 표를 쓴 것 ≠ 41개 영역을 연결한 것.** 표는 지금 코드·계약·LAN 배포를 기준으로 영역마다 "어디까지 실제로 이어졌는지"를 적은 것이다. 이 표를 근거로 "전 영역 통합 완료"라고 보고하지 않는다.

- 기준: backend main 7d05f6acb, pmart-config 7fb2c63(처음 판 cc1e8a7db·db24632 — 같은 날 저녁 클레임 연결·결제/배송 결정 반영), `services/`·`platform-services/` 디렉터리(서비스 실재), `contracts/`, search-service `elasticsearch/*.json`·`logstash/search-index.conf`, 오늘 LAN 대조·평가 결과.
- 서비스 실재 확인(2026-12-01): `cold-chain-service`·`demand-planning-service`·`replenishment-service`·`supplier-service`·`procurement-service`·`transport-routing-service` 는 **저장소에 없다** — 실제 운영 서비스로 적지 않는다.
- 옛 분류 이름(2026-11-30 ops-observation.md)은 영역 이름으로만 쓰고 서비스 존재 증거로 쓰지 않았다.

## 상태 집계
| 상태 | 뜻 | 영역 수 |
|---|---|---|
| 배포·검증 | ES 에 이어졌고 오늘 대조·평가로 확인 | 8 (A01·A02·A03·A04·A07·A09·A13·A34) |
| 일부 연결 | 일부 칸·집계·파생만 이어짐 | 7 (A08·A10·A11·A35·A37·A38·A40) |
| 미연결 | 원본 서비스는 있으나 ES 조회 경로 없음 | 19 (A25·A26 은 "별도 색인 안 만듦" 결정 — 아래) |
| 정책상 제외 | 검색 대상으로 두지 않음(비밀값·운영 로그·시험 자료) | 3 (A29·A39·A41) |
| 원본 미확인 | 원본 서비스가 저장소에 없음·정해지지 않음 | 4 (A18·A19·A22·A27) |

## 연결표
칸: 정본(코드로 확인한 소유 서비스) · 계약(이벤트 타입/토픽·내보내기) · ES(인덱스·문서 단위·쓰기 주체) · 권한(조회 범위) · 임베딩 · 과거/신선도 · 상태 · 증거.

| ID | 영역 | 정본 | 계약 | ES | 권한 | 임베딩 | 과거·신선도 | 상태 | 증거 |
|---|---|---|---|---|---|---|---|---|---|
| A01 | 상품 기준정보 | product-service | ProductVersionPublished(commerce.product.v1, skus[].representative 2026-12-01) | products-v12(상품 1건) — Logstash | 공개(판매 중지 제외) | 사용 — semanticVector, qwen3-embedding:0.6b 1024, semanticInputHash·aiTagList, 사람 결정 tag-decisions.json | 재색인·backfill_sku_ids(505), productVersion | 배포·검증 | product_audit(C-1~C-3·D), skuIds 505/505 |
| A02 | 상품 콘텐츠·표시 | product-content-service | ProductContentPublished + 적재 때 콘텐츠 API 보강 | products(이름·설명·영양·알레르기·원재료·원산지) — Logstash | 공개 | 임베딩 입력의 일부 | contentVersion·contentPublishedAtMs | 배포·검증 | product_audit, 비교표 LAN 확인 |
| A03 | 가격·할인·쿠폰 | pricing-service·promotion-service | PriceVersionEffective(commerce.pricing.v1)·SkuDisplayDiscountChanged(commerce.sku-display-discount.v1) | sku-prices·sku-discounts(SKU 1건) — Logstash | 공개 | 안 함(정형·코드 계산) | priceVersion·seq | 배포·검증(쿠폰은 미연결) | C-2 504/504, §3.2 할인 전 SKU, 가격 조건 위반 0 |
| A04 | 전시·탐색·검색 | storefront·search·hybrid-query | ProductRankingSignalsChanged(commerce.product-ranking.v1, salesWindowDays·computedAt) | products 정렬 칸, search-categories·terms·synonym-rules·log·recent | 공개(최근 검색어는 본인) | 상품 의미 검색에만 | signalsVersion·signalsComputedAtMs(다음 04:40부터) | 배포·검증(진열·배너 미연결) | ranking_audit 층 2·3 불일치 0, §10 Precision@10 1.000 |
| A05 | 고객 계정·프로필 | customer-service | — | 없음 | — | 안 함(개인정보) | — | 미연결 | 조회 목적 미정 — 열려면 최소 칸·보존 정책부터 |
| A06 | 장바구니·관심 상품 | cart-service·customer-service | — | 없음 | (본인) | 안 함 | — | 미연결 | |
| A07 | 주문·주문행 | order-service | order.order.v1 + `GET /internal/order-search-exports`(0.28.0 — mfcName·productId·optionLabel·freeQuantity) | order-search-v1(주문 1건) — search-service OrderSearchProjection·OrderBackfill | 고객 본인·VISIBLE / CS_AGENT·OPERATOR_ADMIN 전체 / MFC 담당 센터(OrderScope) | 안 함(정형 — ID·상태·기간) | 백필 99/99(BF-a259f5c1), statusVersion·indexedAt(asOf) | 배포·검증 | §7 그림자 비교 7조건 불일치 0, 게이트웨이 GET /orders 전환, 질문 종류 평가 70문항(intent-cases.txt) 전부 맞음 |
| A08 | 결제·환불 | payment-service | 별도 계약 없음 — 환불 진행은 claim 사본 refundState(claim-service 가 결제 결과를 받아 둔 값), 주문 사본에 paymentAttemptIds 링크만 | **별도 색인 안 만듦**(사용자 결정 2026-12-01) — 환불은 claim-search, 결제 상태가 필요해지면 order-search 에 칸 추가 | 클레임과 같음 | 안 함 | claim 사본 신선도를 따름 | 일부 연결(환불 상태만) | 결제 질문 빈도를 RAG 질문 기록으로 먼저 확인(후속) |
| A09 | 취소·반품·교환 | claim-service | order.claim.v1(사건 받으면 현재 값 다시 읽음) + `GET /internal/claim-search-exports`(0.16.0 — after/size·claimIds≤100, 고객에게 보일 칸만: 직원 메모·귀책 코드·PG ID·accountId·reasonDetail 빼고) | claim-search-v1(alias claim-search, 클레임 1건, strict) — search-service ClaimSearchProjection·클레임 백필·ClaimRelinker(2분) | 고객 본인·VISIBLE(주문 사본의 고객·센터 접근 칸을 복사, 주문 사본 없으면 PENDING_LINK로 숨김) / CS_AGENT·OPERATOR_ADMIN 은 주문번호 있는 질문만 / MFC 등 다른 직원 제외(ClaimAnswer.scope) | 안 함(정형 — 종류·상태·환불 상태) | 백필(source=CLAIM, 재실행 쓰기 0), indexedAt(asOf) | 배포·검증 | claim_audit.py 원천 55 = 사본 55 불일치 0, LAN 질문(상담원+번호 → 그 주문 클레임, 남의 번호 0건), OrderBackfillIT·OrderQuestionIT, hybrid-query 0.17.1·search 0.19.0 |
| A10 | 리뷰·평가 | review-service | (storefront 가 집계) | products 별점·리뷰 수만 | 공개 | 본문 안 함(미정) | ratingAverage·ratingCount | 일부 연결 | ranking_audit 층 1 리뷰 대조 |
| A11 | 센터 기준정보 | center-master-service | 내부 센터 조회(API) | 없음 — 주문 사본 mfcName 으로 이름만 | 고객 공개 이름만 | 안 함 | — | 일부 연결 | 대조 도구가 API 로 ACTIVE MFC 정본 사용 |
| A12 | 센터 공간·설비 | cdc-location·mfc-location | — | 없음 | 직원·센터 | 안 함 | — | 미연결 | |
| A13 | 재고·LOT·수불 | mfc-inventory(·cdc-inventory) | SkuAvailabilityChanged(mfc.inventory.v1)·availability-exports·**availability-current-exports**(0.55.0)·mfc.sku-handling.v1 | sku-availability(센터×SKU + 체크포인트)·sku-handlings | 공개(판매 가능만) | 안 함 | 백필·체크포인트 changedAt(최신성 STALE/UNAVAILABLE) | 배포·검증(MFC 판매 가능만 — LOT·원장·CDC 미연결) | C-3 3단계 2,525행 불일치 0, 취급 행 없음 9 |
| A14 | 입고·수령·적치 | cdc-inbound·mfc-inbound | — | 없음 | 직원·센터 | 안 함 | — | 미연결 | |
| A15 | 출고·피킹·패킹·인계 | cdc-outbound·mfc-fulfillment | — | 없음 | 직원·센터 | 안 함 | — | 미연결 | |
| A16 | 작업 인력·처리 여력 | mfc-capacity(·cdc-outbound) | — | 없음 | 직원·센터 | 안 함 | — | 미연결 | |
| A17 | 품질·격리·폐기 | cdc-quality·mfc-quality | — | 없음 | 직원·센터 | 사유·문서 선별(미정) | — | 미연결 | |
| A18 | 수요예측·보충·배분 | **독립 서비스 없음**(demand-planning·replenishment 저장소에 없음, `demos/mfc-demand-replenishment` 는 운영 밖) | — | 없음 | — | — | — | 원본 미확인 | 원본부터 정해야 |
| A19 | 공급사·구매조달 | **서비스 없음**(supplier·procurement) | — | 없음 | — | — | — | 원본 미확인 | |
| A20 | 간선 차량·기사·운송사 | fleet-service | — | 없음 | 직원 | 안 함(개인정보 최소) | — | 미연결 | |
| A21 | 간선 운송 계획·수행 | transport-planning·transport-execution(routing 서비스 없음) | — | 없음 | 직원 | 안 함 | — | 미연결 | |
| A22 | 콜드체인·온도 | **서비스 없음**(cold-chain) | — | 없음 | — | 고빈도 원문 제외 | — | 원본 미확인 | |
| A23 | 배송 권역·조건·슬롯 | delivery-serviceability·delivery-capacity | — | 없음 | 공개(가능 여부)·직원 | 안 함 | — | 미연결 | |
| A24 | 라이더 신원·활동·자격 | rider-service | — | 없음 | 본인·배정 범위 | 안 함 | — | 미연결 | 라이더 통합 질문은 후속 |
| A25 | 배차·배송·회수 | delivery-dispatch·delivery-execution | — (주문 사본에 배송 링크·전달 수량만) | 없음(배송 자체) — **별도 색인 안 만듦**(사용자 결정 2026-12-01), 배송 단계는 주문 사본 상태로 | 배정·고객 본인 | 안 함 | — | 미연결(결정: 색인 없음) | 질문 빈도 확인 후 필요하면 order-search 칸 추가 |
| A26 | 위치·이동·도착 예측 | delivery-tracking | — | 없음 — **색인 안 함**(사용자 결정 2026-12-01): 실시간 위치는 바뀌는 속도가 사본과 맞지 않아 delivery 서비스 직접 호출 | 본인·배정 | 고빈도 원문 제외 | 원본이 곧 현재 값 | 미연결(결정: 직접 호출, 아직 구현 안 함) | 질문 빈도 확인 후 구현 여부 결정 |
| A27 | 라이더 수입·정산 | 원장 확인 필요(delivery-execution 쪽?) | — | 없음 | 본인 | 안 함 | — | 원본 미확인 | |
| A28 | 직원·조직·고용 | hr-service | — | 없음 | 인사 권한 | 안 함(민감) | — | 미연결 | |
| A29 | 인증·접근권한 | auth·employee-auth·rider-auth | — | 없음 | — | 금지(토큰·비밀번호) | — | 정책상 제외 | |
| A30 | 승인·정책 변경 | approval-service | — | 없음 | 직원 | 정책 설명 선별(미정) | — | 미연결 | |
| A31 | 고객상담·운영 사건 | case-service | — | 없음(ConsultGuide 는 문서 키워드) | 상담원 | 비식별 내용 선별(미정) | — | 미연결 | |
| A32 | 알림·메시지 | notification-service | — | 없음 | 본인·직원 | 안 함 | — | 미연결 | |
| A33 | 감사·변경 추적 | audit-service | — | 없음 | 운영 | 안 함 | — | 미연결 | |
| A34 | 업무 지식·정책 문서 | integration → chunking → embedding | GitHub 웹훅(docs-relay)·문서 판 | rag-operator·rag-customer(청크 1건, ACTIVE/RETIRED) — chunking-service | OPERATOR / CUSTOMER 범위 | 사용 — pgvector chunk_vector(embedding-service), qwen3-embedding:0.6b | Reconciler(해시·청크 집합·모델 판) | 배포·검증 | RAG 평가·§10 의도 7/7 |
| A35 | 기술·개발·운영 문서 | 허용 저장소(pmart-all-docs) | 같은 경로 | 같은 색인(허용 경로만) | 범위별 | 허용 청크만 | 같음 | 일부 연결 | 수집 허용 경로만 |
| A36 | 이미지·첨부·증빙 | product-content·review·case·delivery-execution·mfc-quality | — | 없음(표시 URL 만) | 각 서비스 | OCR·추출 후속 | — | 미연결 | |
| A37 | 검색·AI 파생 | search·embedding·hybrid-query | — | search-log·recent·terms·synonym-rules·categories, products aiTags·벡터, hybrid DB 직원 대화 | 본인·운영 | 파생 입력·모델 판 관리 | 입력 해시·사람 결정 | 일부 연결 | |
| A38 | 이벤트·연동·처리 상태 | order-orchestration·Kafka·Connect | — | 없음(관측: kafka-exporter) | 운영 | 안 함 | — | 일부 연결(관측만) | |
| A39 | 설정·인프라·관측 | pmart-config·플랫폼 | — | es-logs(별도 — 검색용 아님) | 운영 | 비밀 제외 | — | 정책상 제외(검색 대상 아님) | |
| A40 | 통계·분석·예측 | storefront 등 | ProductRankingSignalsChanged | products 정렬 칸만 | 공개 | 안 함 | 집계 시각 | 일부 연결 | |
| A41 | 시뮬레이션·시험 | 시뮬레이터·fixture | — | 없음(시험 색인만) | 시험 | 시험에서만 | — | 정책상 제외(운영 분리) | |

## 새 영역을 이을 때(§9 원칙)
1. 이 표에서 그 영역의 빈 칸(계약·ES·권한·과거 데이터)을 먼저 채운다 — 원본 서비스의 내보내기 API·이벤트가 없으면 거기부터(원본 서비스 소유 PC 에 요청).
2. 정형 데이터는 필터·정렬·집계로, 설명·정책 같은 의미 검색이 필요한 글만 임베딩.
3. 고객·센터·라이더 범위와 보존 정책을 연결 전에 정한다 — 식별 연결이 안 된 문서는 고객에게 보이지 않게.
4. 기존 ES 인증·TLS·서비스별 계정 그대로(새 영역은 새 계정·역할).
