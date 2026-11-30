# 검색 조회 기능 전체를 rag-query 로 — 계획 (2026-12-01)

- 상태: **진행 중** — ADR-0106 승인(2026-12-01) — 사용자 2026-12-01 "진행할건데 일단 문서만 남겨놔"
- 근거 제안서: `docs/rag/product-search-es-first/proposal-2026-12-01-query-consolidation.md`(사용자 업로드 "PMart 검색 관련 조회 기능의 rag-query-service 통합 제안" 원문)
- 관련: ADR-0104(상품 검색 → rag-query — **이 계획이 고친다**: 0104 는 "자동완성·필터·카테고리 이미지·최근 검색어는 search-service 그대로"), ADR-0103(업무 투영은 search-service·질문 진입점은 rag-query), 상품 검색 정리 `docs/rag/product-search-es-first/README.md`

## 1. 원칙
- **rag-query = 조회**: 준비된 데이터를 어떻게 찾아 돌려줄지. **search-service = 데이터 만들기·최신 유지**: 투영·임베딩·AI 꼬리표·동의어·교정 사전·백필·재색인.
- RAG 기술이 필요해서가 아니라 **검색 조회의 주인을 하나로** 하려고 옮긴다. 옮기는 기능은 LLM·임베딩·판정기를 쓰지 않는다 — ES 를 바로 읽는 전용 컨트롤러.

## 2. 지금 상태 (2026-12-01 계약·코드·게이트웨이로 확인 — 제안서 표를 바로잡음)
| 기능 | 지금 | 옮긴 뒤 |
|---|---|---|
| 상품 검색 `/search/products`·유사 상품 | rag-query | rag-query |
| 최근 검색어 **기록** | rag-query(ES `search-recent` 에 씀) | rag-query |
| 최근 검색어 **조회·삭제** `/me/recent-searches` | search-service(같은 `search-recent` 를 읽고 지움) | **rag-query** |
| 자동완성 `/search/suggestions`(+ 인기 검색어 `popular` 칸) | search-service — 인기 검색어 원천은 rag-query 가 쓰는 검색 기록 | **rag-query** |
| 필터 `/search/filters` | search-service | **rag-query** |
| 카테고리 이미지 `/search/category-images` | search-service | **rag-query** |
| 0건 검색어 `/search/zero-result-keywords`(백오피스 분석 — 제안서에 없음) | search-service — 같은 검색 기록을 읽음 | **rag-query** |
| 동의어 관리 `/search/synonym-rules`·적용 | search-service | search-service |
| 오타 교정 사전·상품 임베딩·AI 꼬리표·색인·투영·재색인 | search-service(+ Logstash) | search-service |

문제: 검색 기록은 rag-query 가 쓰는데 그 기록을 읽는 기능 셋(최근·인기·0건)은 search-service — 읽기·쓰기 주인이 갈라져 있다(상품 검색을 옮기며 생김).

## 3. 지킬 조건
1. **Gateway → rag-query → ES**. search-service API 를 감싸지 않는다(서비스 간 호출을 늘리지 않는다). 공개 URL·응답은 그대로 두고 게이트웨이 목적지만 바꾼다 — 고객앱·백오피스 수정 없음.
2. **자동완성 떼어 놓기**: 자동완성은 글자마다 불려 호출이 많다. Ollama(임베딩·답 생성)를 부르는 경로와 타임아웃·동시 처리 한도·캐시를 따로 둬, Ollama 가 느려도 자동완성이 같이 느려지지 않게.
3. **ES 계정 권한**: rag-query 상품 검색 계정에 `search-recent` 삭제, 필터·카테고리 이미지가 읽는 색인 읽기를 더한다(es-security).
4. **ADR**: ADR-0104 를 고치는 새 ADR(또는 0104 개정 절)에 "검색 조회 전부 rag-query" 를 적는다.
5. 옮긴 뒤 search-service 의 옛 조회 코드는 "나중에 할 일"(상품 검색 README §17 — 옛 상품 검색 코드 정리)과 함께 지운다.
6. 이름(`query-service`)은 지금 바꾸지 않는다 — 계약·배포·게이트웨이를 다 고쳐야 한다.

## 4. 순서 (상품 검색 전환과 같은 방식)
1. ~~ADR~~ — **ADR-0106**(0104 확장) 끝.
2. rag-query 로 조회 코드·계약 옮기기(코드 사본 — 패키지만 바꿈, 계약 경로·응답 같게), 시험(단위·통합).
3. LAN 배포 — 게이트웨이는 아직 search-service. rag-query 직접 호출로 그림자 비교(같은 질의 → 같은 응답).
4. 게이트웨이 전환(되돌리기 = 라우트 지우기), 폰·백오피스 확인.
5. search-service 쪽 옛 조회 코드는 나중에 정리.

예상: 2~4 단계 반나절(4~5시간), 그 뒤 그림자 비교·전환.
