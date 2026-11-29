# 요청 — 운영자 RAG 질문 화면 (rag-query-service 0.4.0)

보낸 영역: platform
받는 앱: backoffice (백오피스 웹)
작성: pmart-backend PC 1, 2026-11-29 — 사용자 "화면에 근거 함께 보여줘야겠다" · "화면 근거는 운영자용" · "일단 pc1 프론트쪽에 보내"
계약: `contracts/openapi/rag-query-service.yaml` 0.4.0
상태: **API 는 LAN 배포됨**(게이트웨이 `/api/v1/rag-searches`, 직원 토큰으로 확인). **근거 본문(`evidence[].content`)도 응답에 담긴다**(0.4.0, 2026-11-29 배포·확인).

## 무엇이 바뀌나
- 새 RAG 질문 경로. 옛 RAG 두 서비스(ai-assistant·customer-assistant)는 2026-11-29 중지했다 — `POST /api/v1/assistant/questions` 는 503 확인(2026-11-29) — 옛 도우미·문서 관리 화면은 같은 서비스라 동작하지 않는다.
  새 RAG 에는 아직 문서 관리·승인·대화 이력 API 가 없다.

## API
`POST /api/v1/rag-searches` — 직원(OPERATOR) 토큰, 헤더 `Idempotency-Key`·`X-Source-System`(공통 규칙), 본문 `{"question": "…"}`(1~500자).

| 응답 필드 | 뜻 |
|---|---|
| `exit` | `ES` 검색만으로 끝(답 없음, 카드 3) · `HYBRID` 벡터까지 감(답이 있을 수 있음) · `NO_ANSWER` 찾지 못함(근거 0) |
| `answer` | 문자열 또는 null. **직원의 `HYBRID` 에서만**, 검사를 통과한 때만 |
| `evidence[]` | 최대 3개. `documentId`·`sectionPath`·`heading`·`documentType`(POLICY 등)·`content`(근거 본문, 마크다운 표가 섞일 수 있음) |
| `decision`·`vectorTop1Cosine`·`embeddingCalls`·`millis` | 진단용. 화면에 보이지 않아도 된다 |

오류: 400(질문 없음·500자 초과), 403(직원·회원 고객이 아님). 서비스 재시작 직후 30초쯤은 503 이 날 수 있다.

## 화면
1. 질문 입력 → 결과.
2. **답은 반드시 근거와 함께** 보여 준다. 답만 보여 주지 않는다 — 답이 틀릴 수 있다(2026-11-29 측정: 직원 24건 중 1건, 그 1건은 정답과 반대였다).
   답에는 "참고용 — 근거를 확인하세요" 같은 표시를 붙인다.
3. `answer` 가 null 이면 근거만 보여 준다. 근거는 `sectionPath`(문서 > 조항)를 제목으로, `content` 를 본문으로.
4. `NO_ANSWER` 면 "관련 문서를 찾지 못했습니다".
5. 질문은 한 번씩 독립 — 이어 묻기(대화 이력)는 없다.

## 아직 없는 것
- 고객 앱용 화면은 이 요청에 없다.

## 담당
백오피스 화면은 `docs/operations/pc-split.md` 의 backoffice 영역(PC 2)이다. PC 1 프론트에서 할지 PC 2 로 넘길지는 사용자 확인.
