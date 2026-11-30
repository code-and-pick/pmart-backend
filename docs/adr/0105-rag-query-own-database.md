# ADR-0105 rag-query 가 자기 DB 를 갖는다 (ADR-0099 "DB 없음" 개정)

- 상태: **초안** (2026-12-01 — 사용자 승인 전)
- 근거:
  - BR-115(옛 customer-assistant·ai-assistant 기능을 새 RAG 로) 추천안 — "rag-query 가 채팅 이력·답변 다시 보기·FAQ 의견용 자기 DB 를 갖는다", 사용자 "그냥 이순서로 다해줘"(2026-12-01 새벽), "그담에 이어서해".
  - 사용자 "문서관리는 빼자. 그냥 관리 정본은 깃허브인거야" — 문서 관리(⑥)는 DB 에 넣지 않는다.
- 관련: ADR-0099(rag-query 검색 신뢰도 — "DB·Kafka 없음"을 이 ADR 이 고친다), ADR-0051(RAG 전용 pgvector — 쓰지 않는다), ADR-0029(설정).

## 배경
- rag-query 는 검색만 하는 상태 없는 서비스로 시작했다(ADR-0099). 옛 두 RAG 서비스(customer-assistant·ai-assistant)를 내리면서 그쪽에 있던 **사용자별 기록** 기능 — FAQ 답 의견(BR-91), 채팅 이력·이어 묻기, 답변 다시 보기·질문 기록 — 이 갈 곳이 없어졌다.
- 이 기록은 다른 서비스 데이터가 아니라 rag-query 가 낸 답·FAQ 에 대한 것이라 rag-query 가 주인이다(서비스마다 자기 DB — 서비스 구조 규칙).

## 결정
1. rag-query 는 **자기 DB `rag_query_service`** 를 갖는다. LAN 은 같은 PC(pc4) 공용 postgres(`postgres-pc4:15432`), 로컬은 `deploy/local` postgres. RAG 전용 pgvector(ADR-0051)는 쓰지 않는다 — 벡터가 아니라 업무 기록이다.
2. 스키마는 Flyway(`db/migration`). LAN 은 마이그레이션 폴더가 있으면 `lan.sh deploy` 가 DB 를 만든다(render.sh `needs_db`).
3. 표:
   - V1 `rag_faq_feedback` — 한 고객 한 FAQ 하나(다시 누르면 마지막 값), 글은 받지 않는다(BR-115 ④).
   - V2 `rag_chat_session`·`rag_answer` — 채팅 이력·답변 다시 보기·질문 기록(BR-115 ①②, 2026-12-01). 사용자 결정("응 그렇게해줘"): **보존 = 마지막 질문에서 14일**(설정 `pmart.rag-query.history.retention`, 하루 한 번 대화째 지움), **질문 원문은 저장하지 않는다**(답 앞부분·근거만). 이어 묻기는 앱이 앞 질문을 요청에 실어 보낸다(서버는 문서 검색에 마지막 하나를 덧붙여 쓰고 버린다). 주문 답은 **주문 ID·그때 시각만**(상태·도착 시간은 금방 바뀌고 개인 주문 정보가 주문 서비스 밖에 한 벌 더 생기므로). 모든 읽기·지우기는 토큰 주체 본인 것만(남의 것은 404).
   - 벡터(pgvector·ES)에 넣지 않는다 — 기록은 ID·시각으로만 찾고, 벡터로 만들 질문 원문도 없다(2026-12-01 사용자와 확인). 비슷한 질문 찾기·답 캐시·장기 기억은 원문 저장과 함께 따로 정한다.
   - 탈퇴한 고객의 기록은 탈퇴 사건을 받지 않으므로 바로 지우지 않고 14일 보존으로 지워진다.
4. 비밀번호는 Vault `config/rag-query-service,lan` 의 `spring.datasource.password`(공용 DB 비밀번호, 다른 서비스와 같은 방식). 저장소·설정 파일에 넣지 않는다.
5. Kafka 는 여전히 쓰지 않는다(Outbox 없음). 기록은 rag-query 안에서만 쓰고 읽는다.

## 결과
- rag-query 배포 전에 Vault 값과 그 뒤 Vault 스냅샷이 필요하다.
- 통합 시험은 PostgreSQL 컨테이너(PostgresContainerSupport)를 쓴다.
- 컨테이너 롤백은 DB 마이그레이션을 되돌리지 않는다 — V1 은 새 표만 만든다.
