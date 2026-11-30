# 단계 C 설계 — 업무 검색 문서·접근 범위·민감정보 최소화 (첫 단위: 주문)

- 작성: Claude(PC 1 백엔드 세션), 2026-11-30 — 지시서 v3 단계 C·D1, 사용자 지시(2026-11-30) "고객 본인·센터·라이더 접근 범위는 검색 계층에서 별도로 강제 · 결제·클레임·배송의 주문 연결은 적재 단계에서 완성 · 소유권 미확정 문서는 공개하지 않음 · 백필은 소유 서비스 스냅샷·내보내기 · 온라인 질문에서 업무 조회 API 를 부르지 않음".
- 결정(2026-11-30 사용자 "정하실 것은 추천안으로 두고 시작"): C1~C6 은 §8 추천대로(C5 값은 측정 뒤). **C1 은 사용자 결정으로 바뀜 — 새 서비스 대신 search-service 에 더한다**("그냥 같이 써"), C2 는 추천대로. 둘 다 ADR-0103(승인). C6 은 서비스 간 요청 O-14 로 올림.
- 상태: **설계안.** 코드·색인·배포·백필 없음. 업무 데이터의 운영 적재·공개는 검색 ES 보안(`2026-11-30-es-search-auth-tls-plan.md`) 검증이 끝난 뒤.
- 근거 관측: `docs/rag/verification/2026-11-30/data-connections/ops-observation.md`(§3 보존 7일, §7 이벤트 필드·재발행 API 없음).

## 1. 공통 봉투 (모든 업무 검색 문서)

| 필드 | 뜻 | 비고 |
|---|---|---|
| `entityType`·`entityId` | `ORDER`·주문 ID 등 | 문서 ID = `entityType:entityId`(재처리해도 같다) |
| `sourceService`·`schemaVersion` | 원천 서비스·이 문서 형식 판 | |
| `sourceVersions` | `{원천: 버전}` — 원천별로 따로 | 주문은 `orderVersion`(= 봉투 `aggregateVersion`). 서로 다른 서비스 버전을 한 줄로 비교하지 않는다 |
| `access` | 아래 §2 | 없으면 **검색되지 않는다** |
| `visibility` | `VISIBLE`·`PENDING_OWNER`(소유권 미확정)·`HIDDEN`(고객이 숨김·삭제) | `VISIBLE` 만 질문 경로에 나온다 |
| `occurredAt`·`indexedAt` | 원천 사건 시각·색인 시각 | 응답의 "반영 기준 시각" |
| `links` | `orderId`·`deliveryIds`·`claimIds`·`paymentAttemptIds` | 질문 하나로 관련 사실을 잇는 열쇠 |

## 2. 접근 범위 — 검색 계층에서 강제

- 문서의 `access`: `customerId`(주문 계정), `centerIds`(MFC), `riderIds`(배정 라이더, 배송 문서), `roles`(보는 직원 역할 묶음, 예 `CS_AGENT`·`MFC_SUPERVISOR`·`OPERATOR_ADMIN`).
- 질문 진입점은 **토큰 주체로 필터를 만든다** — 요청 본문의 범위 값은 받지 않는다.
  - 고객: `access.customerId = 토큰 계정` AND `visibility = VISIBLE`
  - MFC 직원: `access.centerIds ∩ 토큰 센터 ≠ ∅`
  - 라이더: `access.riderIds ∋ 토큰 라이더`(배송 문서만)
  - 운영자: 역할 표에 있는 역할만
- 같은 필터를 키워드·정확 일치·집계·자동완성·벡터(kNN `filter`) **모두에** 붙인다. 필터를 만들 수 없으면(토큰 주체 불명) 검색하지 않는다.
- ES 계정도 나눈다(보안안 §4): 투영 쓰기 계정과 질문 읽기 계정. 읽기 계정이 있어도 필터는 서비스 코드가 강제한다(ES 의 문서 수준 보안은 쓰지 않는 안 — 아래 결정 C4).

## 3. 민감정보 최소화 — 넣지 않는 것

| 원천 | 넣지 않음 | 대신 |
|---|---|---|
| `customer_order_shipping` | 받는 사람 이름·전화·도로명/상세 주소·우편번호·좌표·출입 방법·메모 | 없음(주소 질문은 이 범위 밖) |
| `customer_order` | `delivery_note`(자유 글 — 개인정보가 섞일 수 있음), `pg_transaction_id`, `shopping_address_id` | — |
| 결제 | PG 거래번호·카드 정보·오류 원문 | 결제 시도 ID·상태·금액 |
| 고객 | 이름·연락처·생년 | 계정 ID 만 |
| 배송 | 주소 원문(이벤트에도 없음)·라이더 연락처 | 배송 ID·상태·라이더 ID |

- 로그·실행 기록·검증 보고서에도 위 값을 남기지 않는다(ID·건수만).

## 4. 첫 단위: 주문 문서

- 단위: **주문 1건 = 문서 1건**, 행은 안에 중첩(`lines[]`). 행 단위 집계가 필요해지면 따로 만든다.
- 필드: 주문 ID·화면 주문번호·계정·MFC·상태·도착 날짜/창·배송 방식·금액(상품 합·배송팁·봉투값·총액)·확정 시각, 행(`sku`·`productId`·주문 당시 상품명·옵션·수량·단가·행 금액·취소/배송/반품 수량), `links`.
- 원천 상태 값(관측 2026-11-30 LAN): `CANCELLED` 52 · `COMPLETED` 46 · `PREPARING` 1. ~~상태 계산은 소유 서비스의 상태 그대로(투영이 이벤트 순서로 다시 계산하지 않는다 — §6 내보내기·이벤트가 상태를 싣는다).~~ **정정(2026-11-30 C-1 구현 중 확인)**: 주문 이벤트에는 상태 필드가 없다 — 투영은 이벤트 종류로 상태를 정하고(버전이 클 때만), `PARTIALLY_HANDED_OVER`·`IN_DELIVERY` 는 행 수량(`OrderLineQuantityChanged` HANDOVER)으로는 오지만 상태 이름은 order-service 가 계산하는 값이라 투영이 다시 계산하지 않는다(규칙 복사·재배송 수량 없음), 숨김은 이벤트가 없다. 내보내기(O-14)는 지금 상태를 주므로 백필 때 맞춰지고, 이벤트 보강은 서비스 간 요청 O-15. **O-15 구현(2026-11-30)**: `OrderStatusChanged`(상태마다)·`OrderHidden`(→ `visibility = HIDDEN`) — 투영은 status 를 그대로 쓴다.
- `hidden_at` 이 있으면 `visibility = HIDDEN`(고객 질문에서 제외, 운영 역할만).
- 현재 상품명·현재 가격과 섞지 않는다 — 문서의 상품명·가격은 주문 당시 값.

## 5. 결제·클레임·배송의 주문 연결 — 적재 단계에서

- 결제·클레임·배송 이벤트에는 고객 계정이 없다(관측 §7). 투영기가 **`orderId` 로 주문 문서의 `access` 를 물려받아** 각 문서를 완성한다.
- 들어온 순서가 바뀌어 주문 문서가 아직 없으면 그 문서는 `visibility = PENDING_OWNER`(검색 안 됨)로 두고, 주문이 들어오면 다시 계산한다. 정해진 시간 안에 주인이 정해지지 않으면 보류 목록(지표·경보)으로.
- 주문 문서의 `links` 는 각 원천이 자기 필드만 고친다(필드 소유권) — 배송 이벤트가 주문 금액을 지우지 않게, 오래된 이벤트가 새 값을 덮지 않게 원천별 버전으로 비교.

## 6. 백필 — 소유 서비스 내보내기 (order-service 새 내부 API 안)

`GET /api/v1/internal/order-search-exports?after=<orderId>&size=<n>` (게이트웨이에 없음, 서비스 토큰)
- 응답: 주문 행(§4 필드만, §3 제외 필드 없음)·각 주문의 `version`·`nextCursor`·`asOf`(읽은 시각·트랜잭션 기준).
- 키 커서(주문 ID 순) — OFFSET 아님. 한 쪽은 한 읽기 트랜잭션, 쪽 사이 변경은 증분(Kafka `order.order.v1`)이 버전 비교로 덮는다.
- 업무 명령을 다시 실행하거나 원래 토픽에 다시 발행하지 않는다.
- 순서(지시서 D3·D4): ① 검색용 소비 그룹을 만들어 시작 위치 기록(보존 7일 안에 백필이 끝나야 함) ② 내보내기로 새 색인에 적재 ③ 소비 그룹이 따라잡음(버전이 작으면 버림) ④ 집합·내용·권한 검증 ⑤ 별칭 전환.
- **결정(2026-11-30 사용자 — D-1)**: 주문 첫 백필은 **지금 색인 `order-search-v1` 에 바로**(새 색인·별칭 전환 없이 — 투영이 버전으로 덮어 순서가 섞여도 안전, 색인 정의는 그대로). 새 색인 + 별칭 전환은 색인 정의(매핑)가 바뀔 때 쓴다. 쪽 100건(최대 500)·쪽 사이 0.2초, 시작은 search-service 내부 관리 API, 실행 기록은 search-service DB(`search_backfill_run`).
- 결제·클레임·배송도 같은 모양의 내보내기가 각 소유 서비스에 필요하다(지금 없음) — 주문 다음 단위.

## 7. 질문 경로 응답 상태 (업무 조회 API 없음)

`READY` · `INDEXING_DELAYED`(원천 버전이 소비 위치보다 앞섬·보류 문서 있음) · `NO_MATCH` · `NEEDS_CLARIFICATION`(주문 특정 안 됨) · `UNAVAILABLE`(ES·벡터 장애 — **결과 0건으로 바꾸지 않는다**). 응답에 반영 기준 시각.

- **E-1 구현(2026-11-30, 사용자 결정 4개 추천안)**: rag-query `POST /rag-searches` — 규칙으로 주문 질문을 가르고(없으면 문서), 정해진 문장 틀로 답, 직원 범위는 역할 표(CS_AGENT·OPERATOR_ADMIN 전체 / MFC_SUPERVISOR·MFC_WORKER 담당 센터 / 그 밖 불가), ES 는 rag-query 계정에 order-search* 읽기만 더함. 상태는 READY·NO_MATCH·UNAVAILABLE 만(INDEXING_DELAYED·NEEDS_CLARIFICATION 은 아직 — 번호 없는 직원 질문은 문서로).

## 8. 결정할 것 (추천 먼저)

| # | 내용 | 추천 |
|---|---|---|
| C1 | 투영기(이벤트·내보내기 → 업무 색인, 실행 기록 보관)를 어디에 | **새 서비스 하나(가칭 `search-projection-service`, DB 있음)** — Logstash 는 상태(실행 기록·보류 목록·버전 비교 결과)를 못 들고, rag-query·search-service 는 DB 가 없다. 대안: search-service 에 DB 를 붙여 맡김(서비스 책임이 커짐). 새 컨테이너가 하나 늘어난다 |
| C2 | 질문 진입점 | 지시서 미결 — C1 과 분리해 정한다. 추천은 rag-query 확장(검색 계층만 의존, 업무 API 없음 원칙과 맞음) |
| C3 | 주문 문서 단위 | 주문 1건(행 중첩) |
| C4 | 접근 범위 강제 위치 | 서비스 코드 필터(ES 문서 수준 보안은 유료 기능 여부·운영 복잡도 때문에 쓰지 않음 — 확인 필요) |
| C5 | `PENDING_OWNER` 보류 허용 시간·경보 기준 | 측정 뒤 정한다(값을 세션이 정하지 않음) |
| C6 | order-service 내보내기 API(§6) | 이 모양으로 계약 초안 → order-service 담당 확인 |
