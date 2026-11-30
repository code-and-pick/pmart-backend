# PMart 검색 관련 조회 기능의 rag-query-service 통합 제안

바로픽이 현재 추진하는 조회와 적재의 책임 분리 방향을 일관되게 유지하려면 자동완성, 필터 조회, 카테고리 이미지, 최근 검색어 조회 모두 `rag-query-service`로 이전하는 것이 더 적절하다.

RAG 기술이 필요해서 옮기는 것이 아니라 **상품 검색 관련 조회 기능의 소유권을 통합하기 위해서** 옮기는 것이다.

## 1. 기능별 이전 판단

| 기능 | 현재 서비스 | 권장 서비스 |
|---|---|---|
| 상품 검색 | rag-query | rag-query |
| 유사 상품 검색 | rag-query | rag-query |
| 자동완성 | search | rag-query |
| 필터 조회 | search | rag-query |
| 카테고리 이미지 조회 | search | rag-query |
| 최근 검색어 조회 | search | rag-query |
| 최근 검색어 기록 | rag-query | rag-query |
| 인기 검색어 조회 | 확인 필요 | rag-query |
| 동의어 관리 | search | search |
| 오타 교정 사전 생성 | search | search |
| 상품 임베딩 생성 | search | search |
| 상품 데이터 색인 | search / Logstash | search / Logstash |
| 업무 데이터 투영 | search | search |

특히 최근 검색어는 기록하는 서비스와 조회하는 서비스가 분리되어 있다. 검색 기록의 저장·조회·삭제를 한 서비스에서 담당하는 것이 관리하기 편하다.

## 2. 현재 구조의 문제점

```mermaid
flowchart TD
 A[고객앱] --> G[API Gateway]
 G --> R[rag-query-service]
 G --> S[search-service]
 R --> R1[상품 검색 / 유사 상품 검색 / 최근 검색어 기록]
 S --> S1[자동완성 / 필터 조회 / 카테고리 이미지 / 최근 검색어 조회]
```

기술적으로 잘못된 구조는 아니지만 장기적으로 다음 문제가 발생할 수 있다.

- 검색 관련 API의 관리 주체가 분산된다.
- ES 조회 로직과 설정이 중복된다.
- 상품 검색과 자동완성의 검색 조건이 달라질 수 있다.
- 필터 정책 변경 시 두 서비스를 함께 수정해야 할 수 있다.
- 검색 기록의 읽기·쓰기 책임이 분산된다.

## 3. 권장 최종 구조

```mermaid
flowchart TD
 A[고객앱 · 백오피스] --> G[API Gateway]
 G --> R[rag-query-service]
 R --> Q[상품 검색 · 자동완성 · 필터 조회 · 카테고리 이미지 · 최근/인기 검색어 · 유사 상품 · 주문 조회 · 문서 검색]
 Q --> ES[Elasticsearch: 검색 인덱스 및 업무 데이터 사본]
 DB[업무 DB] --> D[Debezium] --> K[Kafka]
 K --> S[search-service]
 S --> P[업무 데이터 투영 · 상품 임베딩 · AI 태그 · 동의어 관리 · 교정 사전 · 백필/재색인]
 P --> ES
```

기존 Logstash 색인 경로와 문서 벡터 저장소는 도식에서 생략했다.

- **rag-query-service:** 준비된 데이터를 어떻게 검색하고 사용자에게 반환할 것인가.
- **search-service:** 검색에 필요한 데이터를 어떻게 생성하고 최신 상태로 유지할 것인가.

## 4. rag-query-service로 옮기면 LLM을 사용하는가?

아니다. 서비스 이름이 rag-query-service라고 해서 모든 요청에 RAG 파이프라인을 적용할 필요는 없다.

| 기능 | ES 조회 | 임베딩 | LLM 생성 |
|---|:---:|:---:|:---:|
| 자동완성 | O | X | X |
| 필터 조회 | O | X | X |
| 카테고리 이미지 | O | X | X |
| 최근 검색어 | O | X | X |
| 인기 검색어 | O | X | X |
| 일반 상품 검색 | O | X | X |
| 의미 기반 상품 검색 | O | O | X |
| 문서 기반 자연어 답변 | O | 조건부 | 조건부 |

자동완성이나 필터 조회는 충분성 판정기조차 거칠 필요가 없다. 각 전용 컨트롤러에서 ES를 직접 조회하고 응답하면 된다.

## 5. 이전하면서 속도가 느려지지는 않을까?

권장 방식:

```text
Gateway → rag-query → ES
```

비권장 방식:

```text
Gateway → rag-query → search → ES
```

기존 search-service API를 감싸는 방식이 아니라 조회 로직 자체를 이전한다. 이렇게 하면 불필요한 서비스 간 통신은 추가되지 않는다.

기존 공개 API URL은 그대로 유지하고 Gateway의 라우팅 목적지만 변경하면 고객앱 수정도 최소화할 수 있다.

## 6. 실무적으로 고려할 사항

자동완성은 사용자가 글자를 입력할 때마다 발생할 수 있어 일반 상품 검색보다 호출 빈도가 높다.

같은 서비스로 이전하더라도 자동완성의 캐시, 요청 제한, 타임아웃, 동시 처리 자원은 임베딩이나 LLM을 사용하는 경로와 분리하는 것이 좋다. 그래야 Ollama가 느려져도 자동완성까지 느려지는 문제를 방지할 수 있다.

장기적으로 모든 업무 조회를 통합한다면 `rag-query-service`보다 `query-service` 또는 `unified-query-service`라는 이름이 실제 책임에 더 가까워질 수 있다. 지금 당장 이름을 변경할 필요는 없다.

## 결론

**네 가지 기능 모두 이전하는 것을 추천한다.**

기존 GitHub 최종 보고서에서는 자동완성과 필터를 search-service에 남기는 방안을 추천했지만, 그것은 상품 검색 충분성 판정이 필요한 기능만 이전한다는 관점이다.

반면 바로픽이 지향하는 조회 진입점 통합과 데이터 투영 책임 분리라는 관점에서는 검색 관련 조회 기능 전체를 이전하는 것이 더 일관적이다.

이번 판단은 앞서 확인한 GitHub의 ADR-0104와 최종 보고서를 바탕으로 한 아키텍처 제안이며, 추가 코드 수정이나 성능 검증을 수행한 것은 아니다. 표의 현재 상태는 직전 답변의 판단을 유지한 것으로 이번 파일 작성 시 재검증하지 않았다.

- [ADR-0104](https://github.com/code-and-pick/pmart-backend/blob/main/docs/adr/0104-product-search-es-first-in-rag-query.md)
- [상품 검색 전환 최종 보고서](https://github.com/code-and-pick/pmart-backend/blob/main/docs/rag/product-search-es-first/final-report.md)
