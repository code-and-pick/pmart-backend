# RAG 계획·가공 문서

[`../references/`](../references/README.md) 의 원문과 현재 구현(`services/ai-assistant-service`)을 대조해 만든 정리·계획·새 그림을 둔다.

- 원문을 옮겨 적지 않는다. 원문의 어느 부분을 받아들이고 버리는지, 그 이유를 쓴다.
- 결정이 필요한 것은 "결정 대기"로 적고, 사용자가 정하면 날짜와 함께 "결정"으로 바꾼다. 확정된 설계 결정은 ADR 로 옮긴다.
- 파일 이름: `YYYY-MM-DD-<주제>.md`(그림은 같은 이름 `.svg`).

| 파일 | 내용 | 상태 |
|---|---|---|
| [`2026-11-07-references-review.md`](2026-11-07-references-review.md) | 11-07 원문 3개 검토, 현재 구현 대조, 결정 대기 목록 | 작성 |
| [`2026-11-07-report-operator-rag.md`](2026-11-07-report-operator-rag.md) | 운영자용 RAG(백오피스) 구성 보고서 — 구현 상태·흐름·권한·기준선·결정 대기 | 작성 |
| [`2026-11-07-report-customer-rag.md`](2026-11-07-report-customer-rag.md) | 고객용 RAG(고객앱) 구성 보고서 — 계획, 운영자용과 같은 것/새로 만들 것, 결정 대기 C1~C8 | 작성 |
| [`2026-11-07-rag-architecture-backoffice.svg`](2026-11-07-rag-architecture-backoffice.svg) | 백오피스(운영자) 경로 — 현재 구현 기준(원본 그림 문제 1~7 수정, pgvector 만, 결정 대기는 점선). 밝은·어두운 화면 둘 다 | 작성 |
| [`2026-11-07-rag-architecture-customer.svg`](2026-11-07-rag-architecture-customer.svg) | 고객앱 경로 — 계획(운영자 경로에서 그대로 쓰는 것은 실선, 새로 만들 것·결정 대기는 점선) | 작성 |
| [`2026-11-07-rag-architecture-backoffice.en.svg`](2026-11-07-rag-architecture-backoffice.en.svg) · [`2026-11-07-rag-architecture-customer.en.svg`](2026-11-07-rag-architecture-customer.en.svg) | 위 두 그림의 영문판(같은 배치, 글만 영어. 긴 글에 맞춰 화살표 시작점만 옮김) | 작성 |
| [`2026-11-18-es-hybrid-restructure-plan.md`](2026-11-18-es-hybrid-restructure-plan.md) | RAG 구조 개편 계획 — RAG 전용 Elasticsearch(BM25 + kNN → RRF → 리랭커), 1,024토큰 청킹, pgvector 제외. 현재와 차이·단계·결정 대기 Q1~Q14 | **취소**(2026-11-19 사용자 — 개편 안 함, 기록만) |
| [`2026-11-18-es-restructure-decisions.md`](2026-11-18-es-restructure-decisions.md) | 개편 계획 Q1~Q14 사용자 결정(11-18), 덧붙인 질문의 답(캐시·토크나이저·RankingPolicy·이름·digest·PG↔ES 상태 맞추기), 새 확인 사항 2개 | **취소**(2026-11-19 사용자 — 개편 안 함, 기록만) |
| [`2026-11-27-es-hybrid-rag-proposal.md`](2026-11-27-es-hybrid-rag-proposal.md) | 사용자가 준 제안 원문 — PostgreSQL 정본 + ES(BM25 + kNN) 검색 전담 | **제안**(채택 결정 대기) |
| [`2026-11-27-es-hybrid-rag-proposal-review.md`](2026-11-27-es-hybrid-rag-proposal-review.md) | 위 제안 리뷰 — 고칠 사실 3, 빠진 설계 6(근거 없음 판정 기준, **답 가로채기 단계** 등), 가로채기 먼저·병렬 비교는 결정 대기 | 작성 |
| [`2026-11-27-quick-commerce-search-review.md`](2026-11-27-quick-commerce-search-review.md) | 「퀵커머스 직원·고객 검색 아키텍처」(PDF, 원본 안 둠) 리뷰 — 종료 지점 ①ES ②벡터 ③생성, 지금 구조와 비교, 보완 A~G, 넣을 조각 5 | **채택**(사용자 2026-11-27) |
| [`2026-11-27-es-first-hybrid-plan.md`](2026-11-27-es-first-hybrid-plan.md) | ES-First 하이브리드 RAG 계획 — 적재(ES 선 색인 → 임베딩 → pgvector, 폐기 전파), 검색 종료 지점 ①ES ②벡터 ③생성, 부하·시맨틱 캐시·추론 깊이, 단계 P0~P5 | **계획**(방향: PDF 리뷰 채택 11-27, 단계 결정 대기) |
| [`2026-11-30-rag-assistant-consolidation.md`](2026-11-30-rag-assistant-consolidation.md) | 사용자가 준 설계안 원문 — 옛 두 도우미 서비스(ai-assistant·customer-assistant)의 업무 기능을 새 rag-query-service 에 모듈로 합치는 완전 통합(모듈러 모놀리스) | **제안**(결정 대기 — ADR-0051·0097 을 바꾸므로 확정하면 새 ADR) |
| [`2026-11-30-rag-assistant-consolidation-review.md`](2026-11-30-rag-assistant-consolidation-review.md) | 위 설계안 리뷰(Claude, PC 1 백엔드 세션) — ADR-0051·0097 과 충돌, 바탕 서비스 앞뒤 다름, 병목은 Ollama, 빠진 정책(C2~C6)·이전 대상, FAQ 정본 | 작성 |
| [`2026-11-30-es-first-all-data-handoff-v3.md`](2026-11-30-es-first-all-data-handoff-v3.md) | 사용자가 준 Codex 작업 지시서 v3 원문(v2 전체 + 단계 D 백필 절차 D0~D9) — 41개 데이터 영역 ES 중심 통합 조회(온라인 질문에서 업무 API 호출 제외), 부록 A~D 연결표·근거. 운영 관측은 [`../verification/2026-11-30/data-connections/ops-observation.md`](../verification/2026-11-30/data-connections/ops-observation.md) | **지시서**(단계 A 관측 끝, 이후 단계는 승인 대기) |
| [`2026-11-30-es-search-auth-tls-plan.md`](2026-11-30-es-search-auth-tls-plan.md) | 검색 ES 인증·역할·HTTPS 준비안(사용자 A안 + TLS) — 붙는 곳 전부, 계정·권한표, pc3 인증서(SAN es-search), 전환·되돌리기 절차, 결정 E1~E5 | **준비안**(실행 전) |
| [`2026-11-30-stage-c-search-model-design.md`](2026-11-30-stage-c-search-model-design.md) | 단계 C 설계 — 업무 검색 문서 봉투·접근 범위 강제·민감정보 제외표, 첫 단위 주문 문서, 결제·클레임·배송 주문 연결, order-service 내보내기 API 안, 결정 C1~C6 | **설계안** |

그림을 고치면 영문판(`.en.svg`)도 같은 커밋에서 고친다.
