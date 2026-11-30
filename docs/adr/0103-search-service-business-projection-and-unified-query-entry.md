# ADR-0103 업무 검색 투영은 search-service 에 더한다 + 통합 질문 진입점은 rag-query-service 확장

- 상태: **승인** (2026-11-30) — **ADR-0104 가 넓힘**(2026-12-01 승인: 상품 검색까지 rag-query 로)
- 근거:
  - 사용자 2026-11-30 "정하실 것은 추천안으로 두고 시작" → 단계 C 결정 C2(질문 진입점 = rag-query 확장) 등 추천안(`docs/rag/planning/2026-11-30-stage-c-search-model-design.md` §8).
  - C1(투영 처리 주체): Claude 추천은 새 서비스였으나, 사용자 2026-11-30 "기존 상품검색 서비스에 투영용으로 쓸수있어?" → (장단점 설명 뒤) **"그냥 같이 써."** — 서비스를 늘리지 않고 search-service 에 더한다.
  - 지시서 v3(`docs/rag/planning/2026-11-30-es-first-all-data-handoff-v3.md`) §1.3 미결 "투영 처리 주체·질문 진입점", D2 "백필 기록은 적재 계층이 소유, DB 없는 rag-query 에 넣지 않음", 단계 E "새 서비스 신설을 기본값으로 삼지 않음".
- 관련: ADR-0038(검색 ES·Logstash·search-service 책임 — 이 ADR 로 넓어짐), ADR-0088, ADR-0096~0099, ADR-0051.

## 배경
- 목표: 상품·주문·배송·재고·문서 등을 ES 중심 한 질문 흐름에서 조회한다. **온라인 질문은 업무 조회 API 를 부르지 않는다**(지시서 v2·v3 §1.1).
- 업무 데이터를 ES 검색 문서로 만드는 투영이 필요하다: 이벤트(Outbox·Debezium·Kafka)와 소유 서비스 내보내기(백필 — 토픽 보존 7일, 관측 `docs/rag/verification/2026-11-30/data-connections/ops-observation.md` §3)를 원천별 버전으로 수렴시키고, 결제·클레임·배송을 주문에 이어 접근 범위를 완성하고, 주인 미확정 문서는 숨긴다(단계 C 설계 §1~§6).
- 그러려면 백필 실행 기록·보류 목록·원천 버전을 둘 **DB** 가 필요하다. Logstash 는 상태가 없고, rag-query 는 DB 가 없다(v3 D2 도 rag-query 를 배제).

## 결정

### 1. 업무 검색 투영은 search-service 에 더한다 (C1)
- search-service 에 **자기 DB**(LAN 공용 PostgreSQL pc2, DB·계정 `search_service` — 서비스마다 DB, 다른 서비스 DB 직접 접근 금지 규칙 그대로)를 붙인다. 지금 끈 `DataSourceAutoConfiguration` 을 켠다.
- 하는 일: 업무 이벤트 구독(**검색 전용 소비 그룹** — 기존 업무 소비자 offset 은 건드리지 않음), 소유 서비스 내보내기 받기(O-14 주문부터), 업무 검색 색인 쓰기, 백필 실행 기록·보류·원천 버전 보관.
- 상품 투영은 지금처럼 Logstash, 문서 투영은 chunking-service — 바꾸지 않는다.
- 업무 명령을 다시 실행하거나 원래 토픽에 다시 발행하지 않는다.
- **같이 쓰는 대가를 줄이는 조건**(사용자에게 설명한 것 — 상품 검색이 고객이 바로 쓰는 기능이라):
  1. 투영·백필은 **별도 스레드 풀 + 속도 제한**으로 돌려 검색 요청과 자원을 나눈다(값은 측정 뒤 정한다).
  2. ES 계정을 둘로: 상품 검색용 `pmart-search-service`(지금 범위)와 업무 투영용 `pmart-search-projection`(업무 색인 쓰기만). 고객 주문 문서 읽기 권한은 search-service 에 주지 않는다.
  3. **설정 스위치로 투영만 끌 수 있게**(장애 때 상품 검색만 살린다) — 기본 꺼짐.
  4. 패키지를 나눠 둔다(`com.pmart.search.projection.*`) — 나중에 떼어 내기 쉽게.
- 남는 위험(받아들임): 같은 프로세스라 투영 쪽 장애가 프로세스를 멈추면 상품 검색도 멈춘다. 배포도 같이 된다. pc2 메모리 부담이 는다.

### 2. 통합 질문 진입점 = rag-query-service 확장 (C2)
- 이미 ES-First 판정·벡터 보완·답 생성·토큰 주체로 범위를 정하는 화면 경로(`POST /api/v1/rag-searches`)가 있다. 여기에 업무 색인 조회(정확 식별자·필터·집계)를 더한다.
- 의존은 **검색 계층만**: ES(업무 색인 읽기 계정), embedding-service(벡터), Ollama(생성). 업무 서비스 API·DB 를 부르지 않는다.
- 접근 범위는 이 서비스 코드가 토큰 주체로 필터를 만들어 모든 질의(정확·키워드·집계·벡터)에 붙인다(단계 C 설계 §2). 문서용 판정 기준(핵심어 0.7·상대 차 0.1·코사인 0.58)은 문서에만 쓴다.
- ADR-0099 의 범위를 넓힌다(문서 → 문서 + 업무 색인). ADR-0051 의 고객·운영자 분리는 새 RAG 에서 이미 한 서비스가 범위별로 처리한다 — 업무 색인도 범위 필터 + ES 계정 분리로 한다.

## 대안
| 대안 | 결과 |
|---|---|
| 새 서비스 `search-projection-service`(Claude 추천) | 사용자 결정으로 안 함 — 서비스·컨테이너를 늘리지 않는다 |
| Logstash 로 업무 투영 | 상태·합치기·보류를 못 든다 |
| 소유 서비스마다 ES 직접 쓰기 | 쓰기 권한 50개, 서비스 사이 합치기 불가 |
| 질문 진입점을 새 서비스로 | rag-query 가 가진 판정·벡터·생성·범위 처리를 두 벌로 둔다 |

## 결과·할 일
- `docs/architecture/service-map.md` search-service 책임·DB·구독 갱신(구현할 때 같은 커밋), 이벤트 구독 목록 `docs/architecture/events.md`, search-service 계약에 내부 관리 경로(백필 시작·멈춤·상태).
- LAN: pc2 PostgreSQL 에 `search_service` DB·계정(비밀은 Vault), ES 계정 `pmart-search-projection`(보안 준비안 §4 에 추가).
- 업무 색인 운영 적재·공개는 검색 ES 보안 전환·검증 뒤(ES 보안 준비안 §7). 배치는 search-service 그대로 pc2 — 투영을 켜기 전에 pc2 메모리를 잰다.
