# 요청 — 문서 질문 화면에 주문 답 보이기 (rag-query-service 0.5.0)

보낸 영역: platform
받는 앱: backoffice (백오피스 웹 — `features/ragSearch/RagSearchPage.tsx`)
작성: pmart-backend PC 1, 2026-11-30 — ADR-0103 단계 E-1(사용자 "E-1 진행해줘", 결정 4개 추천안)
계약: `contracts/openapi/rag-query-service.yaml` 0.5.0
상태: 백엔드 구현·시험 끝. LAN 은 **주문 답 스위치 꺼짐**(`pmart.rag-query.orders.enabled=false`) — 이 화면이 받을 준비가 되면 켠다(켜는 것은 PC 1).

## 무엇이 바뀌나
같은 `POST /api/v1/rag-searches` 가 **주문 질문**이면 주문 검색 색인에서 답한다. 요청은 그대로(`{question}`).

- 주문 질문으로 보는 것: 질문에 **화면 주문번호 8자리**가 있을 때(직원은 이때만).
- 직원 범위(토큰으로만 — 요청에 범위 칸 없음): `CS_AGENT`·`OPERATOR_ADMIN` 은 모든 주문(고객이 숨긴 주문 포함), `MFC_SUPERVISOR`·`MFC_WORKER` 는 토큰 담당 센터 주문만, 그 밖 역할은 주문을 찾지 않고 지금처럼 문서 답.
- 응답 차이:
  - `exit`: 새 값 `ORDER`. 이때 `evidence` 는 **빈 목록**.
  - `answer`: 정해진 문장(모델 아님). 예 `주문번호 11111111(매운 라면): 배송 중. 도착 예정 11월 30일 13:00~14:00.`
  - `orders` (새 칸, 주문 질문이 아니면 null):
    - `status`: `READY`(찾음) · `NO_MATCH`(그 번호·범위에 주문 없음) · `UNAVAILABLE`(주문 색인 장애 — "없음"이 아님)
    - `items[]`: `orderId`·`orderNumber`·`status`·`statusLabel`(고객 앱 주문 목록과 같은 말)·`productSummary`(첫 상품 + 외 n건)·`arrivalStart`·`arrivalEnd`·`totalAmount`·`confirmedAt`
    - `asOf`: 색인 반영 시각
  - 민감정보(받는 사람·전화·주소·메모·PG 번호)와 접근 범위 칸은 응답에 없다(색인에도 없다).

## 지금 화면에서 생기는 일 (고쳐 주실 것)
- `RagSearchPage.tsx` 의 `notFound = result.exit === 'NO_ANSWER' || result.evidence.length === 0` 때문에 **`exit: ORDER` 응답이 "찾지 못했어요"로 보인다**(깨지지는 않음).
- 요청:
  1. `exit === 'ORDER'` 이면 `answer` 를 답으로 보이고(모델 답이 아니니 "참고" 꼬리표 `answerCaution` 은 빼도 됨 — 화면 판단), `orders.items` 를 주문 카드(번호·상태 문구·상품 요약·도착 예정·금액)로.
  2. `orders.status === 'NO_MATCH'` → 답 문장 그대로("찾은 주문이 없어요 …"), `UNAVAILABLE` → 답 문장 그대로 + 다시 시도 안내(빈 결과로 보이지 않게).
  3. 목(`mocks/ragSearchHandlers.ts`)에 `exit: ORDER` 예시 하나.
- 주문 카드에서 주문 상세로 가는 링크는 이 요청 범위 밖(필요하면 따로).

## 확인 방법 (스위치를 켠 뒤)
직원 토큰(CS_AGENT)으로 LAN 의 실제 주문번호 하나를 넣어 묻는다 — `exit: ORDER`, `orders.status: READY`.
