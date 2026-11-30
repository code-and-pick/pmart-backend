# 요청 — 상담 도우미 칸을 새 RAG(rag-query) 경로로 바꾸기

보낸 영역: platform
받는 앱: backoffice (백오피스 웹 — 상담 접수 화면 옆 "상담 도우미" 칸)
작성: pmart-backend PC 1, 2026-12-01 — 사용자 "응 옮겨"(BR-115 ⑤: 옛 RAG 기능을 새 RAG 로)
결정: ADR-0093(상담 도우미 — 바뀌지 않음), ADR-0105(rag-query 자기 DB — 도우미는 DB 안 씀)
계약: `contracts/openapi/rag-query-service.yaml` **0.11.0** `GET /api/v1/rag-consult-guides`(태그 `consult`)
상태: **끝**(2026-12-01) — 사용자 "상담 도우미 화면 경로 변경은 여기서해"로 PC1 백엔드 세션이 pmart-clients 84c7e298 에 직접 반영·LAN 백오피스 배포(version.txt 84c7e298). PC1 프론트에 알림.
앞 요청: `2026-11-28-request-cs-consult-assistant.md`(옛 ai-assistant `GET /assistant/consult-guides`)

## 무엇이 바뀌나
- 옛 RAG(ai-assistant)를 내리면서 상담 도우미도 새 RAG(rag-query)로 옮겼다. 하는 일은 같다: 문의 종류·회원 조회 여부·주문 상태로 **본인 확인 절**과 **정책 근거 몇 개**를 먼저 보여 준다. LLM 없음, 저장 안 함, 개인정보·식별자를 보내지 않는다.
- 근거는 운영자 문서 색인(rag-operator)을 키워드로 검색한 조각이다(검색어는 설정 — 옛 값 그대로).

## 화면에서 바꿀 것
| 옛 | 새 |
|---|---|
| `GET /api/v1/assistant/consult-guides` | `GET /api/v1/rag-consult-guides` |
| 질의 `category`·`memberFound`·`orderStatus`, 헤더 `X-Source-System` | **같다** |
| 응답 `identity`·`policies` = `Citation`(path·section·authority·lifecycleStatus·asOf·excerpt …) | `ConsultEvidence`: `chunkId`·`documentId`(문서 경로)·`sectionPath`(절 경로)·`heading`·`documentType`·`excerpt` |
| `indexSnapshotId` | **없음** |

- 근거 카드는 `heading`(없으면 `sectionPath`)을 제목으로, `excerpt` 를 본문으로, `documentId` 를 출처로 보이면 된다. 옛 권위·지위 표시(authority·lifecycleStatus)는 새 색인에 없으니 빼 주세요.
- 오류는 같다: 잘못된 종류 400, 상담원(CS_AGENT·OPERATOR_ADMIN)이 아니면 403, 검색 장애 503 → 도우미 칸만 "지금 안내를 불러오지 못했습니다", 접수는 그대로.
- 더 물을 것이 있으면 같은 칸 아래 자유 질문은 이미 옮긴 `POST /api/v1/rag-searches`(업무 도우미와 같은 것)를 쓴다.

## 확인
- LAN 직원 토큰(상담원 역할)으로 종류를 바꿔 가며 본인 확인 절과 근거가 바뀌는지.
- 옛 경로는 ai-assistant 를 내리면 사라진다 — 화면을 새 경로로 바꾼 뒤 알려 주세요.
