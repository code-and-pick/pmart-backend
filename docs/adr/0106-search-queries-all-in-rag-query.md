# ADR-0106 검색 조회 기능 전부를 rag-query 로 — 조회는 rag-query, 데이터 만들기는 search-service (ADR-0104 확장)

- 상태: **승인** (2026-12-01 — 사용자 업로드 제안서 검토 뒤 "진행할건데 일단 문서만 남겨놔" → "응 일단 main으로 맞추고 개정하고나서 바로 문서는 푸시해줘")
- 근거:
  - 제안서 "PMart 검색 관련 조회 기능의 rag-query-service 통합 제안"(원문 `docs/rag/product-search-es-first/proposal-2026-12-01-query-consolidation.md`).
  - 계획 `docs/rag/planning/2026-12-01-search-query-consolidation-plan.md`(제안서 표를 계약·코드·게이트웨이와 맞춘 것).
- 관련: ADR-0104(상품 검색 → rag-query — 미정으로 남긴 "인접 경로 `/search/suggestions`·`/search/filters`·`/me/recent-searches` 도 옮길지"를 이 ADR 이 정한다), ADR-0103(업무 투영은 search-service, 질문 진입점은 rag-query), ADR-0088(상품 의미 검색), ADR-0073(동의어·오타).

## 배경
- ADR-0104 로 상품 검색·유사 상품·검색 기록 쓰기는 rag-query 로 옮겼다(게이트웨이 2026-11-30 전환).
- 그 결과 **검색 기록은 rag-query 가 쓰는데, 그 기록을 읽는 기능 — 최근 검색어 조회·삭제, 인기 검색어(자동완성 응답 `popular`), 0건 검색어(백오피스 분석) — 은 search-service** 에 남았다. 같은 ES 색인(`search-recent`·검색 기록)을 두 서비스가 나눠 쓰고 지운다.
- 자동완성·필터·카테고리 이미지도 search-service 에 남아, 검색 조회 API 의 주인이 둘로 갈렸다(ES 조회 로직·설정 중복, 상품 검색과 자동완성의 조건이 달라질 위험, 필터 정책을 바꿀 때 두 서비스를 함께 고쳐야 함).

## 결정
1. **조회는 rag-query, 데이터 만들기·최신 유지는 search-service.** RAG 기술이 필요해서가 아니라 검색 조회의 주인을 하나로 하려고 옮긴다.
2. rag-query 로 옮기는 것:
   - 자동완성 `GET /search/suggestions`(인기 검색어 `popular` 포함)
   - 필터 `GET /search/filters`
   - 카테고리 이미지 `GET /search/category-images`
   - 최근 검색어 조회·삭제 `/me/recent-searches`
   - 0건 검색어 `GET /search/zero-result-keywords`(백오피스)
3. search-service 에 남는 것: 동의어 관리(`/search/synonym-rules`·적용), 오타 교정 사전 만들기, 상품 임베딩·AI 꼬리표, 색인·업무 투영·백필·재색인(+ Logstash).
4. **Gateway → rag-query → ES.** search-service API 를 감싸지 않는다(서비스 간 호출을 늘리지 않는다). 공개 URL·요청·응답은 그대로 두고 게이트웨이 목적지만 바꾼다 — 고객앱·백오피스는 고치지 않는다.
5. 옮기는 기능은 **LLM·임베딩·충분성 판정기를 쓰지 않는다** — 전용 컨트롤러가 ES 를 바로 읽는다.
6. **자동완성은 무거운 경로와 떼어 놓는다**: 글자마다 불려 호출이 많으므로 Ollama(임베딩·답 생성)를 부르는 경로와 타임아웃·동시 처리 한도·캐시를 따로 둔다 — Ollama 가 느려져도 자동완성이 같이 느려지지 않게.
7. rag-query 상품 검색 ES 계정에 필요한 권한을 더한다(`search-recent` 삭제, 필터·카테고리 이미지가 읽는 색인 읽기 — es-security).
8. ~~서비스 이름은 지금 바꾸지 않는다~~ → **2026-12-01 이름을 `hybrid-query-service` 로 바꿈**(사용자 "hybrid-query-service 이걸로 해줘"·"지금 바로") — 모듈·패키지 `com.pmart.hybridquery`·계약 파일·설정 파일·게이트웨이 업스트림·배치·Vault 경로 `config/hybrid-query-service,lan`·DB `hybrid_query_service`. 설정 키 `pmart.rag-query.*`·지표 `pmart.rag.*`·ES 계정 `pmart-rag-query`·`pmart-rag-product` 는 그대로(바꾸면 설정·권한·대시보드를 또 고쳐야 해서).

## 진행 방식
- ADR-0104 와 같다: 코드 사본(패키지만 바꿈)·계약 경로 같게 → 시험 → LAN 배포(게이트웨이는 아직 search-service) → rag-query 직접 호출로 그림자 비교(같은 질의 → 같은 응답) → 게이트웨이 전환(되돌리기 = 라우트 지우기) → 폰·백오피스 확인.
- search-service 의 옛 조회 코드는 "나중에 할 일"(상품 검색 README §17 — 옛 상품 검색 코드 정리)과 함께 지운다.

## 결과
- 검색 기록의 쓰기·읽기·삭제가 한 서비스(rag-query)에 모인다.
- 검색 조회 API·ES 조회 설정이 한 곳이라, 상품 검색과 자동완성·필터의 조건이 어긋나지 않는다.
- rag-query 는 이름과 달리 RAG 가 아닌 조회도 맡는다 — 책임은 서비스 문서·이 ADR 에 적고, 이름은 그대로 둔다.
