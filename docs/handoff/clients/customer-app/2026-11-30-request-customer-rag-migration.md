# 요청 — 고객앱 AI 상담을 새 RAG(rag-query)로 옮기기

보낸 영역: platform
받는 앱: customer-app (고객앱 AI 상담)
작성: pmart-backend PC 1, 2026-11-30 — 사용자 "고객앱도 새 RAG 로 옮길 거야"(PC1 프론트 전달) → "일단 응 추천대로. 이거 수정하는거 오늘 내로 하자"
계약: `contracts/openapi/rag-query-service.yaml` 0.5.0 (main)
상태: **백엔드는 LAN 에서 지금 바로 동작**(고객 문서 색인·주문 답 스위치 켜짐). 화면 수정만 남음 — **2026-11-30 안에**.

## 왜
옛 고객 상담 서비스 customer-assistant 는 2026-11-29 중지됐다. 고객앱 AI 상담·자주 묻는 질문(`/customer-assistant/faqs`)·최근 주문 고르기(`/customer-assistant/recent-orders`)가 지금 동작하지 않는다.

## 답 (질문 1~6)
1. **경로**: 같은 `POST /api/v1/rag-searches` `{question}` 을 **회원 고객 토큰**으로. 범위는 서버가 토큰으로 정한다(고객 → 고객 문서·자기 주문). 고객 전용 경로·다른 계약 판 없음. 비회원·라이더 토큰은 403. 헤더 `Idempotency-Key`·`X-Source-System`.
2. **답 문장**: 고객 **문서 질문은 `answer` 가 null**(근거만) — 사용자 결정 유지(2026-11-29 측정 고객 18건 중 2건 틀림). 화면은 **근거 문서 카드**로(`evidence[]`: `sectionPath`·`content`·`documentType`). 단 **주문 질문**(`exit: ORDER`)은 정해진 문장 `answer` + `orders.items` 카드가 온다(모델 아님 — 백오피스와 같은 모양).
3. **대화 이력**: 없다(질문 한 번 = 답 한 번). 채팅 목록·이력 화면은 **숨긴다**.
4. **자주 묻는 질문·최근 주문 고르기**: 대신할 API 없음 → 두 화면 **숨긴다**. 최근 주문은 "내 주문 언제 와요?" 같은 질문이 주문 카드로 답한다. 고객 FAQ 목록이 꼭 필요하면 따로 요청(백엔드에서 새 API).
5. **고객 근거 범위**: 고객 색인(rag-customer)은 `customer/` 문서만 — 2026-11-30 확인 문서 29개·조각 197개(APP_GUIDE 127·FAQ 70), **직원 문서 없음**. `content` 에 직원용 내용이 섞이지 않는다.
6. **LAN**: 회원 고객 토큰으로 지금 바로 쓸 수 있다.

## 응답에서 고객 화면이 볼 것
- `exit`:
  - `ES`·`HYBRID` — 문서 근거가 있음: `evidence[]` 카드(최대 3개). `answer` 는 null.
  - `NO_ANSWER` — 근거 없음: "관련 안내를 찾지 못했어요" 류 + 고객센터 안내(빈 결과로).
  - `ORDER` — 주문 질문: `answer`(문장) + `orders.items`(주문번호·`statusLabel`(고객 앱 주문 목록 문구와 같음)·`productSummary`·도착 예정·금액·`confirmedAt`). `orders.status` `NO_MATCH` 는 `answer` 문장 그대로("찾은 주문이 없어요 …"), `UNAVAILABLE` 은 문장 + 잠시 뒤 다시.
- 주문 답에는 **숨긴 주문·남의 주문이 나오지 않는다**(서버가 토큰으로 거른다). 번호 없이 물으면 최근 주문 3개, 질문 낱말이 상품명에 맞는 주문이 먼저.
- 방법·정책 질문("주문 취소는 어떻게 하나요?")은 주문이 아니라 문서 근거로 간다.

## 고쳐 주실 것
1. AI 상담 화면이 `customer-assistant` 대신 `POST /rag-searches` 를 부르고, 위 `exit` 별로 보인다(문서 → 근거 카드, 주문 → 문장 + 주문 카드).
2. 채팅 목록·이력, 자주 묻는 질문, 최근 주문 고르기 화면은 숨긴다(진입점 포함).
3. 계약 0.5.0 으로 gen:api(이미 backoffice 에서 맞춘 `RagSearchResult` 와 같음).

## 확인 방법
LAN 회원 고객 토큰으로: "포인트 적립 돼요?"(문서 근거 또는 NO_ANSWER), "내 주문 언제 와요?"(주문이 있으면 `exit: ORDER`·READY).
