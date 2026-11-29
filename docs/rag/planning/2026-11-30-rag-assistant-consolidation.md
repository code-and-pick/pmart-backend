# 바로픽 AI Assistant 및 RAG 서비스 통합 설계 방안

## 1. 서론

기존 `customer-assistant-service`와 `ai-assistant-service`는 단순한 RAG 서비스가 아니라 업무 API 호출과 RAG를 결합한 AI Assistant 서비스에 가깝다. 기존 업무 기능을 보존한다고 해서 기존 컨테이너까지 반드시 유지해야 하는 것은 아니다.

현재 바로픽의 LAN 인프라, 응답 지연, 공통 Ollama 모델 사용 및 향후 단일 PC 개발 환경을 고려하면, 기존 두 Assistant의 기능을 신규 `rag-query-service`에 모듈 단위로 통합하는 방식을 우선 검토할 만하다. 전체 시스템은 MSA를 유지하되 AI Assistant 영역은 모듈러 모놀리스(Modular Monolith)로 구성한다.

## 2. 통합 전후 구조

```mermaid
flowchart TD
    G[API Gateway] --> C[customer-assistant-service]
    G --> A[ai-assistant-service]
    C -. 제안된 분리형 연동 .-> R[rag-query-service]
    A -. 제안된 분리형 연동 .-> R
    R --> ES[Elasticsearch]
    R --> E[embedding-service]
    R --> O[Ollama]
    E --> P[pgvector]
```

위 그림은 앞서 검토한 분리형 목표 구조이며, 현재 실제 프론트엔드 호출 경로가 모두 이와 같다고 확인된 것은 아니다.

```mermaid
flowchart TD
    G[API Gateway] --> S
    subgraph S[통합 AI Assistant Service - 단일 JVM]
        C[고객 모듈] --> R[공통 RAG 모듈]
        A[운영자 모듈] --> R
        C --> B[업무 API 클라이언트]
        A --> B
    end
    B --> D[주문 및 상품 등 업무 서비스]
    R --> ES[Elasticsearch]
    R --> E[embedding-service]
    R --> O[Ollama LLM]
    E --> P[pgvector]
```

고객과 운영자 기능은 코드 수준에서 분리하되 동일 JVM에서 실행한다. 오케스트레이터 역할은 유지하며 RAG 호출은 HTTP 대신 내부 메서드 호출로 처리한다. 백오피스 BFF는 그림에서 간략화를 위해 생략했다.

## 3. 실무에서 통합을 선택하는 이유

- 동일한 기술 스택, 개발팀, 모델 및 검색 인프라를 공유하는 경우
- 독립적인 배포와 확장의 필요성이 상대적으로 낮은 경우
- 서비스 간 동기 HTTP 호출 및 운영 복잡도가 큰 경우
- 메모리 사용량과 응답 속도가 중요한 경우
- 기능 변경이 서로 밀접하게 연관되는 경우

서비스 분리의 이점보다 비용이 커지면 통합하는 것도 합리적인 실무 선택이다.

## 4. 아키텍처 비교

| 항목 | 기존 Assistant + 공통 RAG | 공통 라이브러리 | 완전 통합 |
|---|---|---|---|
| Assistant/RAG 컨테이너 | 3개 | 2개 | 1개 |
| JVM | 3개 | 2개 | 1개 |
| 내부 RAG 호출 | HTTP | Java 메서드 | Java 메서드 |
| 코드 중복 제거 | 가능 | 가능 | 가능 |
| 메모리 절약 | 제한적 | 일부 가능 | 상대적으로 유리 |
| 고객·운영자 독립 배포 및 확장 | 가능 | 가능 | 불가능 |
| 장애 격리 | 유리 | 유리 | 상대적으로 불리 |
| 운영 복잡도 | 높음 | 중간 | 낮음 |
| 초기 이전 작업량 | 중간 | 중간 | 높음 |

공통 라이브러리 방식은 독립 rag-query-service를 종료한다는 가정이다. 통합은 JVM, 커넥션 풀, 스레드 풀 등의 중복 비용을 줄일 가능성이 있지만 실제 성능 개선은 측정해야 한다.

## 5. 서비스별 처리 방향

| 서비스 | 방향 |
|---|---|
| customer-assistant-service | 고객 업무 기능을 통합 서비스로 이전 |
| ai-assistant-service | 운영자 업무 기능을 통합 서비스로 이전 |
| rag-query-service | 통합 서비스의 기반 |
| integration-service | 독립 유지 |
| chunking-service | 독립 유지 |
| embedding-service | 독립 유지 |
| Elasticsearch, pgvector, Ollama | 유지 |

RAG 관련 애플리케이션 컨테이너는 검증 완료 후 6개에서 4개로 감소할 수 있다. 문서 적재 파이프라인은 질문 처리와 실행 시점 및 부하 특성이 다르므로 독립 유지한다.

## 6. 내부 패키지 구조 제안

```text
ai-assistant-service/
├── customer/
│   ├── api/
│   ├── application/
│   ├── order/
│   ├── product/
│   ├── faq/
│   └── security/
├── operator/
│   ├── api/
│   ├── application/
│   ├── conversation/
│   ├── consult/
│   └── security/
├── rag/
│   ├── retrieval/
│   │   ├── elasticsearch/
│   │   ├── vector/
│   │   └── ranking/
│   ├── generation/
│   ├── prompt/
│   ├── validation/
│   └── citation/
├── knowledge/
│   ├── document/
│   ├── version/
│   └── management/
└── infrastructure/
    ├── ollama/
    ├── persistence/
    ├── client/
    └── config/
```

통합 서비스 이름은 역할상 ai-assistant-service가 적합할 수 있으나 이름 변경은 필수가 아니다. 위 패키지는 목표 설계이며 실제 저장소 구조가 아니다.

## 7. 질문 처리 흐름

```mermaid
flowchart TD
    A[API Gateway] --> B[인증 및 권한 검사]
    B --> C{질문 유형 분류}
    C -->|업무 질문| D[주문 상품 API 또는 FAQ DB 조회]
    C -->|지식 질문| E[공통 RAG 모듈]
    E --> F[ES-First 검색]
    F --> G{근거 충분 여부}
    G -->|부족| H[벡터 검색 및 RRF]
    G -->|충분| I[답변 방식 결정]
    H --> I
    I -->|필요시| J[LLM 생성 및 검증]
    I -->|직접 답변 또는 근거 부족| K[응답 구성]
    J --> K
    D --> K
```

주문 조회, 상품 검색, FAQ 조회, 채팅 이력 등 기존 비LLM 기능은 유지한다. 정책 및 매뉴얼 질문은 신규 검색 엔진과 기존 LLM 생성·인용 검증·완전성 검증·재생성·발췌 기능을 활용한다. 근거가 부족하면 답변을 거절한다.

## 8. 통합 위험 및 대응

| 위험 | 대응 |
|---|---|
| 고객에게 운영자 문서 노출 | 권한 및 검색 범위 강제 분리 |
| 운영자 LLM 요청으로 고객 지연 | 스레드 풀 및 동시 요청 제한 분리 |
| 하나의 프로세스 장애로 양쪽 중단 | Bulkhead, Circuit Breaker 적용. 단, 프로세스 장애 자체는 격리되지 않음 |
| 기존 API 계약 변경 | Gateway 라우팅 및 기존 API 계약 유지 |
| 기존 DB 데이터 유실 | DB 통합과 서비스 통합을 별도 단계로 진행 |
| 문서 관리 기능 손실 | 코드 및 데이터 보존, 쓰기 기능 잠금 |
| 배포 시 양쪽 영향 | 회귀 테스트 및 점진적 전환 |

서비스를 통합한다고 DB까지 즉시 통합할 필요는 없다. 기존 고객 DB와 운영자 DB를 별도 DataSource로 연결하고 안정화 이후 정리할 수 있다.

## 9. 최종 추천 및 전환 조건

현재 바로픽에서는 완전 통합 방식을 우선 검토한다.

- 기존 고객·운영자 업무 기능 및 API 계약 보존
- 고객·운영자 권한 및 문서 검색 범위 분리
- 기존 LLM 생성 및 검증 기능 보존
- 신규 ES-First 검색 구조 활용
- 백오피스 문서 수정 기능 일시 잠금 및 기존 승인 문서와 GitHub 정본 차이 확인
- 문서 변경용 Outbox → Debezium → Kafka 연동 보류
- 기존 DB 및 색인 보존, 통합 검증 완료 후 기존 컨테이너 종료
- 기존·신규 응답 시간 P50/P95/P99, 동시 처리량, 정확도, 메모리 및 장애 영향 비교

MSA라고 해서 모든 기능을 독립 서비스로 분리해야 하는 것은 아니다. 업무 경계와 실행 환경의 분리 수준은 운영 비용, 보안, 성능 및 장애 격리를 기준으로 결정한다.

## 10. 검증 범위 및 한계

본 문서는 앞서 확인한 소스 코드 및 Git 이력과 바로픽 인프라 조건에 기반한 설계 제안이다. 실제 통합 작업은 수행하지 않았다. 메모리 절감량, 응답 속도 개선 폭, DB 의존성, 실제 API 호출 경로 및 장애 격리 문제는 추가 검증이 필요하다. 완전 통합은 확정된 구현 결정이 아니라 우선 검토할 대안이다.
