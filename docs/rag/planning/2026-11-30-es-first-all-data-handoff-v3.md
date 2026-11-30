# Claude Code 작업 지시서 v3 — PMart 전체 데이터 ES First 통합 조회·백필

작성·개정 시각: 2026-11-30 11:36 (Asia/Seoul)  
버전: v3 — 기존 독립형 지시서 전체 내용 유지, 단계 D에 기존 데이터 백필 실행 절차 통합.  
상태: 사용자 방향을 반영한 리팩토링 작업 지시서. 구조 선택 중 미확정 사항은 아래에 명시한다.  
전달 방식: **이 MD 한 파일만 다른 컴퓨터로 전달하면 된다.** 기존 연결표, 운영 확인, 결함 근거, 구현·검증 기준, 백필·증분 수렴·재개·전환 절차, 서비스별 목록을 본문과 부록에 포함했다. 별도 MD·JSON·PDF·이미지 첨부를 먼저 받을 필요가 없다. 소스 경로는 상대 컴퓨터의 동일 저장소에서 찾기 위한 **저장소 기준 경로**이며, 작성 PC의 절대경로에 의존하지 않는다.

## 0. 먼저 실행할 지시

이 문서의 사용자 결정을 기준으로 PMart의 41개 데이터 카테고리를 ES First 통합 조회로 연결하라. **이미 적재된 업무 DB 데이터는 유지한다. 초기 검색 데이터는 소유 서비스의 스냅샷/내보내기로 백필하고, 기존 Outbox·Kafka의 증분과 수렴시킨다. 구체적 작업 지시는 단계 D(D0~D9)에 있다.** 먼저 기존 운영 관측과 이 문서의 코드 조사 기준을 맞춘 뒤, 검색 투영·백필·증분·권한·임베딩 복구 작업을 구체화하고 단계별로 구현한다. 새로운 전체 조사를 제안하는 데서 멈추지 말고, 포함된 연결표를 출발점으로 사용한다.

**이 문서는 이전 작업 지시서의 ‘업무 조회 API 연결/정본 API 재확인’ 제안을 대체한다.** 기존 `OrderClient`를 통합 질문 경로에 옮기는 것은 이번 목표가 아니다. 업무 API를 호출해서 조회 결과를 완성하거나 장애 시 API로 우회하는 설계를 추가하지 않는다.

다만 이 문서를 받은 것만으로 미확정 서비스 병합·신설·벡터 저장소 이전을 승인된 결정처럼 취급하지 않는다. 기존 사용자 승인 범위는 유지한다. 저장소의 운영 변경·배포 규칙을 따르고, 이미 결정된 ES 중심 조회 방향을 다시 승인받으려 하지 않는다.

## 1. 확정된 목표와 범위

### 1.1 확정된 결정

1. **온라인 검색·조회는 ES 중심**이다. 상품·주문·배송·재고·고객·클레임·승인·정산·문서 등 필요한 정보를 ES 검색 모델에 갖춘다.
2. **온라인 통합 질문 처리에서 업무 조회 API 호출은 제외한다.** 조회할 때 주문/재고/배송/상품 콘텐츠 등 업무 서비스에 필드를 보강하거나 최신 값을 확인하러 가지 않는다. 각 서비스 DB를 직접 읽는 것으로 우회하지도 않는다.
3. 키워드·정확한 식별자·필터·집계 검색은 ES에서 먼저 처리한다. 의미 검색이 필요한 경우에만 벡터를 보완하고, 필요할 때 근거 기반 답변을 생성한다.
4. **업무 실행은 기존 서비스 책임**이다. 주문 생성·취소·결제·재고 예약 등의 명령 API는 유지한다. 이번 통합 조회 작업이 기존 앱의 전체 업무 API를 제거하는 작업은 아니다. 검색 결과만으로 업무 성공을 확정하지 않는다.
5. 부족한 데이터는 **검색 모델·적재 경로를 보완**해 해결한다. 데이터가 아직 안 왔거나 신선도 기준을 넘으면 ‘미반영/지연/확인 불가’를 응답하고, 업무 조회 API를 자동 호출하지 않는다.
6. 고객 본인·센터·역할·배정 라이더 등 접근 권한을 검색 계층에서 강제한다. 권한 검증 자체를 생략한다는 뜻이 아니다. 기존 인증·세션 검증은 유지한다.
7. 41개 카테고리는 모두 상태와 처리 계획을 가진다. 비밀값, 미구현 원천, 과도한 고빈도 원본 등은 제외/요약/후속 사유를 명시한다. ‘모든 정보 사용’은 모든 비밀·원본 행·로그를 무제한 임베딩한다는 뜻이 아니다.

### 1.2 호출 경계

| 구간 | 이번 기준 |
|---|---|
| 질문 → ES, 검색 전용 서비스/어댑터 | 허용. 내부에서 업무 조회를 다시 호출하는지 추적 필요 |
| 질문 → 벡터 검색/임베딩/답 생성 | 필요할 때 허용. ES와 동일 권한·객체 버전 적용 |
| 질문 → 주문/배송/재고/고객/가격/콘텐츠 등 업무 조회 API | **제외. 보강·fallback·최신성 확인 모두 제외** |
| 질문 → 타 서비스 업무 DB 직접 조회 | **제외. API 호출을 DB JOIN으로 대체하지 않음** |
| 사용자 인증·토큰·세션 검증 | 유지. 업무 데이터 조회와 구분 |
| 원천 → 이벤트 → ES 투영 | 적재 경로. 질문 처리 경로와 분리 |
| 초기 백필/배치 | 소유 서비스의 내보내기·스냅샷·재발행·기존 이력으로 수행. 온라인 조회 의존성을 만들지 않음 |
| 기존 상품 적재의 콘텐츠 API 보강 | 현재 존재하는 **비동기 적재 경로**로 기록. 즉시 제거를 요구하지 않으며, 신규 구조에서 이벤트만으로 완결할지 별도로 결정 |
| 기존 앱의 주문·결제·취소 API | 기존 기능 유지. 새 RAG가 명령을 수행하는 기능은 이번 범위 밖 |

### 1.3 아직 결정하지 않은 사항

- 통합 질문 진입점의 소유 서비스: `rag-query-service` 확장인지, 검색 계층 위의 다른 진입점인지.
- 이벤트를 ES 검색 문서로 만드는 처리 주체: 기존 Logstash 확장과 별도 projection 처리의 역할.
- 상품 ES 벡터와 문서 pgvector를 계속 분리 사용할지, 나중에 이전할지. **통합 관리가 물리적 저장소 일원화를 뜻하지 않는다.**
- 인덱스 분리·공통 envelope·첫 릴리스 범위·도메인별 신선도 목표·저장/보존 예산.

이 항목들은 실제 의존성과 자원 측정에 근거해 추천안을 만들고, 필요한 구조 결정만 사용자에게 제시한다. 41개 업무 API 의존성을 한 곳에 모으는 비교안은 목표에서 제외한다.

## 2. 출처와 현재 운영 기준

### 2.1 정적 조사 범위

Codex는 작성 PC의 코드·DDL·계약을 읽었고, 운영 데이터는 직접 대조하지 못했다. 조사 기준은 다음과 같다.

- backend HEAD: `85982b51057f5bcf38a27b0dcf4300fcc6489e82`
- config HEAD: `6be34f864fdaba676925db0c4dcdefd61ac623e9`
- clients HEAD: `a3d362fa2bec1d7567e556401d042562c09296de`
- 수집 목록: 자체 DDL이 있는 서비스 44개, 서비스별 테이블 정의 453개, 계약 API operation 1,116개. **운영 DB의 실제 테이블/행 수가 아니다.** 공통 라이브러리 표는 별도다.
- API 메서드 override/직접 Mapping과 계약 operationId를 매칭했으며, 미매칭을 자동으로 미구현으로 단정하지 않았다. 빈 감사 API와 재색인 API는 추가 확인했다.
- 이벤트 목록은 계약 이름에 해당하는 main Java 문자열 참조다. 발행·소비·상수·주석 참조를 포함한다. 실제 발행/수신/전송 성공은 별도로 확인한다.
- 작업 PC의 체크아웃·배포 버전과 다르면 변경분부터 확인한다. 이 조사 기준으로 다른 PC의 신규 변경을 덮어쓰지 않는다.

### 2.2 사용자에게 전달된 Claude의 LAN 조사

다음은 **사용자가 전달한 Claude Code의 읽기 전용 관측**이다. Codex가 재측정한 값이 아니며 현재 시각의 값이라고 고정하지 않는다. Claude가 보유한 관측 시각·명령·배포 버전으로 보완한다.

| 항목 | 전달받은 관측 |
|---|---|
| 업무 서비스 | services/ 아래 50개. 옛 ai-assistant/customer-assistant 두 개만 중지, 나머지는 LAN 가동 |
| 없는 서비스 6개 | cold-chain, demand-planning, replenishment, supplier, procurement, transport-routing (각 `-service`) — 코드·배포 없음 |
| ES | pc3 es-search 단일 서버, 기존 상품 검색과 자원 공유 |
| products | alias → products-v11; 505문서, **505개 모두 semanticVector 존재** |
| sku-prices / sku-discounts / sku-handlings | 각각 504 / 331 / 504문서 |
| search-* | search-log, search-recent, search-terms, search-synonym-rules 존재. ‘21,633 등’은 개별 인덱스별 원래 관측으로 보완 |
| 문서 인덱스 | rag-operator → v2: 651청크; rag-customer → v2: 197청크 |
| 구 인덱스 | alias 없는 products-v10, 504문서 잔존. 이번 지시서가 삭제 권한을 주는 것은 아님 |
| 없는 업무 인덱스 | 주문·배송·재고·고객·클레임·승인·정산 |
| Kafka Connect | pc3 outbox-서비스 커넥터 41개 RUNNING |
| Ollama | pc2 하나, 상품/문서가 같은 qwen3-embedding을 사용 |
| 벡터 | 상품은 ES, 새 문서는 pgvector |
| 새 rag-query | 문서만 검색; 업무 조회 API/DB 없음; OPERATOR/CUSTOMER 수준 분리 |

**상품 미임베딩이 현재 발생했다고 보고하지 않는다.** 상품은 검색 경로 분리와 복구 로직 결함이 확인된 상태다. 문서 역시 부분 누락을 놓치는 결함과 실제 청크 누락 여부는 구분한다. RUNNING 커넥터 수만으로 task 상태·payload 완전성·과거 이력 보존·소비 지연까지 확인됐다고 하지 않는다.

## 3. 현행 흐름과 목표 흐름

### 3.1 현행 구조

```text
상품 업무 저장 + Outbox
  → Debezium → Kafka 5개 토픽 → Logstash (+ 게시 콘텐츠 API 보강)
  → products / sku-prices / sku-handlings / sku-discounts
  → search-service의 SemanticEnricher → Ollama → products.semanticVector

GitHub 지정 문서 → integration → chunking → rag-operator / rag-customer
  → embedding 알림 및 주기 대조 → Ollama → pgvector
  → rag-query (ES 신뢰도 판단 → 필요 시 벡터 보완 → 선택적 생성)

옛 customer-assistant 코드: 주문 API 조회 + 상품 검색 API 조회 + 별도 문서 벡터
옛 ai-assistant 코드: 상품 검색 API 조회 + 별도 문서 벡터
  ※ 두 옛 서비스는 전달받은 운영 관측에서 중지 상태

주문/배송/재고 등: 업무 데이터·API·사건은 존재하나 ES 업무 검색 문서는 없음
```

상품 Logstash 입력 토픽은 `commerce.product.v1`, `commerce.pricing.v1`, `mfc.sku-handling.v1`, `commerce.product-ranking.v1`, `commerce.sku-display-discount.v1`이다. Debezium 커넥터 템플릿의 table.include.list는 `public.outbox_event`; 모든 업무 테이블 INSERT를 ES로 복제하는 설정이 아니다.

### 3.2 목표 구조 — 조회 중 업무 API 호출 없음

```mermaid
flowchart TD
    DB["기존 업무 DB · 도메인 서비스"] --> EV["Outbox → Debezium → Kafka"]
    BF["기존 데이터 스냅샷 · 내보내기 · 재발행"] --> PJ["도메인별 검색 문서 투영"]
    EV --> PJ
    DOC["문서 · 파일 추출"] --> PJ
    PJ --> ES[("ES: 상품 · 주문 · 배송 · 재고 · 문서 등")]
    ES --> ET["임베딩 대상 텍스트 · 버전 선별"]
    ET --> EM["공통 작업 관리 · Ollama"]
    EM --> VS[("벡터: ES 또는 pgvector")]

    U["통합 질문"] --> AUTH["인증 · 대상별 조회 범위 확정"]
    AUTH --> Q["질의 계획: ID · 필터 · 키워드 · 집계"]
    Q --> ES
    ES --> CHECK{"근거·신선도·대상 식별 평가"}
    CHECK -->|"충분"| RES["구조화 결과 · 선택적 근거 기반 답변"]
    CHECK -->|"의미 검색 보완 필요"| VQ["동일 권한으로 벡터 검색"]
    VQ --> VS
    VS --> VERIFY["ES 유효 버전·권한과 다시 대조"]
    VERIFY --> RES
    CHECK -->|"미반영 · 지연 · 범위 불명"| PEND["확인 불가 · 반영 대기 · 추가 질문"]
```

벡터 검색은 의미상 보완이며, ES나 업무 사실의 반영 지연을 해결하지 않는다. 숫자·상태·금액·수량은 유효한 ES 구조화 필드에서 가져온다. ES의 반영 기준 시각을 응답에 포함하며, 비동기 사본을 원천과 항상 즉시 일치하는 값이라고 주장하지 않는다.

### 3.3 기존 상품 검색의 숨은 업무 조회도 확인

현재 `search-service`의 `ContentAvailabilityClient`는 검색 결과에 가용 정보를 붙이려고 product-content API를 호출한다. `CategoryTreeClient`도 카테고리/필터 자료를 API로 가져오는 경로가 있다.

**통합 질문이 기존 `/search/products`를 부른다는 이유만으로 ‘업무 API 호출 0’이라고 판정하면 안 된다.** 전이 호출까지 추적한다. 선택지는 검색 전용 어댑터에서 ES만 조회하거나, 기존 서비스에 ES만으로 응답하는 분리된 경로를 제공하는 것이다. 기존 앱의 상품 검색 기능은 회귀 없이 보존한다. 통합 조회에 필요한 가용/취급/카테고리 정보는 미리 ES에 투영한다.

### 3.4 보존·재평가할 현재 문서 검색 기준

| 항목 | 기존 문서 RAG의 코드·시험 설정 기준 |
|---|---|
| ES 질의 | ACTIVE 청크, content / sectionPath^2 / title BM25, 후보 기본 20 |
| 운영자 정렬 | POLICY ×1.5. 신뢰도 판단은 가중치 전 raw BM25 점수 |
| ES 종료 | SearchConfidenceEvaluator: coverage ≥0.7 AND relGap ≥0.1, 상위 3개 근거 카드 |
| 벡터 보완 | embedding-service로 질문 벡터 검색. 벡터 1위 코사인 <0.58 또는 결과 없음이면 NO_ANSWER |
| 결합 | BM25/벡터 각 상위 10개를 RRF k=60으로 결합, 근거 3개 |
| 답 생성 | OPERATOR의 HYBRID 경로에서 설정 enabled일 때만 qwen3:4b. 고객은 근거만. 운영 enabled 상태는 별도 설정 확인 |
| 모델 | 새 문서 qwen3-embedding:0.6b, 1024차원. 모델 판과 실제 설정은 운영 기록으로 확인 |

저장소의 과거 평가 기록도 기준선으로 참고할 수 있다. 다음은 **2026-11-28/29의 기록**이며 이번 리팩토링의 테스트 결과나 현재 운영 품질을 의미하지 않는다.

- 11-28 실제 하이브리드 평가: 선택한 저신뢰 14문항 모두 벡터 호출. 근거 있는 10문항의 상위 3개 정답 포함이 ES만 4건에서 최종 6건으로 증가. 근거 없는 4문항은 모두 거절.
- final 평가의 ES 조기 종료 오답 0건은 종료 표본이 5건으로 작다. 전 도메인의 안전성을 보장하지 않는다.
- RRF가 벡터 1위 정답을 상위 3개 밖으로 밀어내는 사례와 코사인 0.58 근처의 오거절/오수락이 있었다.
- 11-29 직원 생성 재측정: HYBRID 24건 중 답변 17건, 그중 오답 1건 기록. 고객 18건은 생성하지 않음. 답변 숫자 검사만으로 의미상 오답을 모두 잡을 수 없다.
- 기록 위치: `docs/rag/verification/2026-11-28/es-first-v2/`의 README/hybrid-live, `docs/rag/verification/2026-11-29/answer-generation/README.md`. 필요한 판단 근거는 위에 요약했으며 전달 파일 의존성은 없다.

## 4. 기존 코드에서 확인된 결함과 미연결 지점

### 4.1 문서 Reconciler — 부분 청크 손실을 놓침

경로: `services/embedding-service/src/main/java/com/pmart/embedding/application/Reconciler.java`

```java
Map<String, String> inEs = es.activeDocuments(s);
Map<String, String> inDb = store.activeDocuments(s);
Set<String> docs = new HashSet<>(inEs.keySet());
docs.addAll(inDb.keySet());
for (String d : docs) {
  if (!Objects.equals(inEs.get(d), inDb.get(d)) && queue.enqueue(s, d)) {
    n++;
  }
}
```

pgvector 비교 원천 (`infrastructure/VectorStore.java`):

```sql
SELECT document_id, min(content_sha256)
FROM chunk_vector
WHERE access_scope = ? AND is_active
GROUP BY document_id
```

청크 일부가 빠져도 남은 청크의 문서 해시가 같으면 재처리가 잡히지 않는다. DocumentEmbedding.sync 안의 chunkId·모델 일치 검사는 sync가 호출된 다음에야 수행된다.

수정 조건:

- 문서별 활성 chunkId 집합 또는 동등한 완전성 지표, 문서 버전·모델 판을 대조한다.
- ES 조회 실패/부분 페이지를 문서 삭제로 해석하지 않는다. 검증된 삭제/퇴역만 전파한다.
- ES 문서 집계 10,000개·문서당 청크 조회 1,000개 상한을 확인하고 전체 순회를 구현한다. 미수집 영역을 pgvector에서 지우지 않는다.
- 현재 nearest SQL은 scope/is_active만 필터하므로 모델 판 전환 때 문서·질문 벡터 일치 정책을 추가한다.
- 정상 문서는 재임베딩하지 않고 캐시·멱등성·재시도 제한을 유지한다.

### 4.2 상품 SemanticEnricher — 벡터 존재 검사 없음

경로: `services/search-service/src/main/java/com/pmart/search/application/SemanticEnricher.java`

```java
req.put("size", 2000);
// _source: productId, name, description, originText,
//          primaryCategoryId, semanticHash
String hash = SemanticRules.hash(s, props.embeddingModel(), props.tagModel());
if (hash.equals(d.path("semanticHash").asString(null))) {
  continue;
}
```

해시만 같으면 벡터가 실제 없어도 skip한다. 현재 505개 모두 벡터가 있으므로, 운영 누락 사건과 잠재적 복구 결함을 구분한다.

수정 조건:

- 같은 해시+벡터 없음/잘못된 차원/모델 판 불일치를 탐지하는 기준을 만든다.
- 2,000건 이후 전체 순회와 반복 실패 상품 때문에 뒤 상품이 계속 처리되지 않는 상황을 해결한다.
- 505개를 무조건 재임베딩하지 않는다. 격리된 테스트에서 결함을 재현하고 변경분만 처리한다.
- `SemanticRules.embeddingText`의 실제 입력은 상품명+카테고리 경로+AI 태그+설명 앞 400자다. 원산지·영양·알레르기·이미지·현재 재고가 모두 벡터에 들어 있다고 해석하지 않는다.

### 4.3 MFC LOT 검색 — 발행은 있고 투영이 없음

발행 코드: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/LotStockPublisher.java`

- 사건: `MfcLotStockChanged`, 토픽: `mfc.lot-stock.v1`, 키: `mfcId:lotId`.
- payload: LOT/SKU/상품명/바코드, 소비기한·제조일, H/Q/E/R 수량, 위치·품질·업무 상태, depleted, retainUntil, version 등.
- 재발행 API: `POST /api/v1/internal/lot-stock-republications?mfcId=...` (적재용 명령이며 온라인 조회 API가 아님).
- 현재 상품 Logstash 입력에는 해당 토픽이 없다. search-service의 매핑/별칭/API에도 요청된 `mfc-lots`가 없다.
- 기존 요구: 큰 version만 반영, 지난 LOT도 마지막 움직임 후 1년까지 검색 보존, 센터 권한, 상품명/바코드/SKU/LOT 검색.
- **예약 R만 바뀐 경우 이 사건을 내지 않는다는 기존 규칙이 있다.** 이 사건만으로 ‘현재 가용 재고’를 정확히 투영했다고 주장하지 않는다. 예약 변화까지 반영할 사건/버전과 소유 서비스의 변경을 별도로 설계한다.
- 상품명은 LOT 사건 재발행/이동 전까지 바뀌지 않을 수 있으므로 상품 변경의 연계 갱신을 정의한다.

### 4.4 기타 범위 차이

- 새 문서 입력은 기본 `.md`이고 README.md를 제외한다. chunking은 `operator/**`, `customer/customer_app/**`, `customer/faq/**`만 범위에 포함한다. 전체 저장소/PDF/이미지/OCR 수집은 없다.
- 기존 Assistant DB의 knowledge_document/FAQ와 새 GitHub 문서는 별도 원천이다. 내용이 중복될 수도 있으므로 실제 누락은 ID·해시·버전·범위로 비교한다.
- 일반 감사 조회 AuditEntriesController는 빈 클래스다. 내부 일반 감사 기록도 미구현(default 501). PII 열람 감사는 구현되어 있다. 모두 ‘감사 시스템 구현 완료’라고 합치지 않는다.
- search-service의 reindex-requests는 계약만 있고 default 501. 운영 재색인 절차와 자동 백필 API를 혼동하지 않는다.
- CDC 리콜은 현재 코드에 DDL·컨트롤러·RecallIssued 발행 구현이 있다. 오래된 문서의 ‘다음 단계’ 설명보다 코드를 우선한다.
- 신규 RAG 설정/게이트웨이 라우트는 Codex의 로컬 config 사본과 backend 시험 사본이 달랐다. 운영 Config Server의 실제 버전을 기준으로 정리한다.

## 5. 구현 작업 순서

### 단계 A — 운영 기준 확정과 데이터 계약

1. 부록의 41개 카테고리를 유지한다. 서비스/테이블·사건·토픽·소비자·ES·벡터·권한·온라인 호출 경계를 운영 자료로 보완한다.
2. ‘데이터 원천 없음’, ‘검색 투영 없음’, ‘투영 누락’, ‘벡터 누락’, ‘질문 경로 미연결’을 분리한다.
3. 각 projection의 필요 필드와 현재 사건 payload를 비교한다. 없는 필드는 소유 서비스의 이벤트/스냅샷 계약에 추가하는 계획을 만든다. 온라인 API 보강으로 대체하지 않는다.
4. 상품은 상품 단위, 주문은 주문/주문행, 배송은 배송 단위 등 원천의 집계 단위를 먼저 고정한다. 서로 다른 단위를 비교해서 누락 건수를 계산하지 않는다.
5. 실제 누락은 ID 차집합·버전·ACL·벡터 차원/모델로 확인한다. 건수만 같은 것은 완료 증거가 아니다.

완료 기준: 41개 행의 현황·실제 누락·미연결·계약만·제외 사유가 구분되고, 관측 시각과 근거가 있다.

### 단계 B — 기존 복구 결함 개선

Reconciler와 SemanticEnricher를 §4 기준으로 수정·검증한다. 모델 이전/서비스 위치 선택과 독립적으로 진행할 수 있는 작업이다. 실제 운영 복구는 로컬 테스트 성공과 별도로 보고한다.

### 단계 C — ES 검색 문서와 증분 투영 구현

필수 공통 정보(필드명은 제안이며 실제 계약으로 확정):

| 정보 | 목적 |
|---|---|
| entityType, entityId, sourceService | 객체 종류·전역 충돌 방지·원천 추적 |
| sourceVersion, schemaVersion | 역순 사건 방어·스키마 전환 |
| customerId, centerIds, assignedRiderId, visibility/role scope | 대상별 접근 통제 |
| orderId, deliveryId, sku, claimId 등 관계 ID | 질문에 필요한 연관 데이터 연결 |
| occurredAt, indexedAt, 유효 기간 | 원천 시점·적재 시점·유효 상태 구분 |
| deleted/retired/status | 삭제·취소·비공개 전파 |
| textHash, embeddingModelVersion, embeddingStatus | 임베딩 대상·갱신·복구 추적 |

- 원천은 기존 서비스가 계속 소유한다. 검색 투영은 읽기용 파생 데이터다.
- 여러 서비스가 한 문서를 갱신하면 **서비스별 필드 소유권과 버전**을 둔다. 서로 다른 서비스의 버전 숫자를 하나의 전역 순서로 비교하지 않는다.
- 중복·역순·누락·부분 업데이트·삭제·취소·대량 변경·DLT 재처리 규칙을 구현한다.
- 중첩된 주문행/다수 배송으로 집계가 중복되지 않도록 문서/집계 모델을 정한다.
- 개인·센터 범위 필터는 클라이언트가 임의 지정하지 못하고 신뢰된 주체 정보로 제한한다. 집계·자동완성·하이라이트도 동일하게 적용한다.
- ES 색인/alias 이름은 신규 설계로 명시한다. 예시 이름을 이미 운영 중인 이름처럼 기록하지 않는다.

### 단계 D — 기존 데이터 백필과 증분 연결: 실제 작업 지시

**기존 업무 DB는 유지하고, 이미 저장된 데이터를 검색용 ES 문서로 소급 적재한다.** 상품 등록·주문 생성·결제·재고 이동 같은 업무를 다시 실행하는 작업이 아니다. 백필은 오프라인/비동기 적재 경로이며 온라인 질문의 업무 조회 API 의존성을 만들지 않는다.

#### D0. 데이터별 시작 방식

| 대상 | 시작 상태 | 실행할 작업 |
|---|---|---|
| 상품 | 전달된 운영 관측에서 505문서·벡터 505개 | 현행 검색 문서·벡터 재사용. 신규 통합 조회에 부족한 필드만 투영 보강. 실제 모델/원문 불일치나 누락이 확인된 대상만 임베딩 |
| 문서 | rag-operator 651 / rag-customer 197청크; pgvector 경로 있음 | scope·chunkId·원문 버전·모델 판 대조. 누락·고아·구버전만 복구. 기존 DB 문서와 GitHub 문서는 먼저 정본/중복 관계 확정 |
| 주문·배송·재고·고객·클레임 등 | 원천 DB는 있으나 해당 ES 인덱스 없음 | 검색 모델 정의 → 증분 수집 준비 → 기존 데이터 스냅샷/내보내기 → 새 ES 인덱스 백필 → 변경분 따라잡기 |
| 미구현 여섯 전용 서비스 | 계약만 있고 코드·배포 없음 | 백필할 원천이 있다고 가정하지 않음. MFC 임시 구현 등 실제 원천만 대상 |
| 구 인덱스 | products-v10 등 잔존 | 재사용/롤백/폐기 필요성을 따로 판단. 신규 백필 준비를 이유로 삭제하지 않음 |

위 문서 수는 과거 관측값이다. 실행 전 현재 집합을 다시 확인하고 실행 기록에 남긴다. 모든 데이터를 처음부터 다시 임베딩하는 작업으로 시작하지 않는다.

#### D1. 첫 백필은 주문 하나의 수직 경로로 검증

첫 구현 단위로 **주문 검색 모델의 기존 데이터 백필 + 신규 변경 반영 + 본인 주문 ES 조회**를 권장한다. 업무 API를 불러서 결과를 완성하지 않는다. 이후 배송, MFC LOT/재고, 나머지 카테고리로 확장한다. 상품·문서는 기존 경로를 활용하면서 보강/복구한다.

주문 문서 예시 필드(아직 확정된 매핑 이름은 아님):

```text
entityType / entityId / sourceService / schemaVersion
orderId / customerId / centerId / 관련 deliveryId
주문행: 상품·SKU 식별자, 주문 당시 상품명·수량·금액 스냅샷
주문 상태 / 취소·완료 등 상태 사실 / 관련 사건 식별자
sourceVersion / occurredAt / indexedAt / 유효·삭제 상태
접근 범위 / 권한 정책 버전
```

- 주문과 주문행 중 무엇을 ES 문서 단위로 삼을지 정한다. 원천 행 수와 ES 문서 수를 서로 다른 단위로 비교하지 않는다.
- `customer_order`, `customer_order_line`, 배송 연결 등 원천 관계는 소유 서비스 내부에서 내보낸다. 통합 검색 서비스가 다른 서비스의 DB를 직접 JOIN하지 않는다.
- 같은 문자열이라도 주문번호·상품 ID·배송 ID는 타입을 포함해 구분한다. ES 문서 ID는 안정적이고 재처리해도 동일해야 한다.
- 현재 가격·현재 상품명과 주문 당시 스냅샷을 섞지 않는다. 확정되지 않은 실행 성공을 조회 결과로 만들어 내지 않는다.

#### D2. 작업 명세를 먼저 남긴다

각 도메인 백필마다 다음을 기록한다.

| 구분 | 필수 명세 |
|---|---|
| 대상 | 도메인·서비스·테이블/파일·범위·문서 단위·제외 조건 |
| 원천 획득 | 소유 서비스의 내보내기/스냅샷/재발행 방식, 원천 버전 및 관측 기준 |
| 변경 수집 | 기존 토픽, 추가 필요 사건/필드, 새 검색 소비자 그룹, 파티션별 시작 위치 |
| 검색 모델 | 문서 ID·필드 소유권·ACL·삭제 규칙·버전 비교·보존 기간 |
| 실행 자원 | batch/rate·동시성·메모리/디스크 예산·중단 조건 |
| 실행 관리 | runId·단계·체크포인트·실패/DLT·재개·중복 처리 방식 |
| 검증 | 원천/ES/벡터 집합 대조, 표본 내용 검증, 권한·질의 회귀 |
| 전환 | 대상 버전 인덱스·alias·전환 조건·롤백·전환 후 관찰 |

검색 소비자·백필 실행기의 관리 상태는 적재 계층에서 소유한다. DB가 없는 rag-query에 편의상 백필 원장을 넣는 것으로 시작하지 말고, 구현 환경에 맞는 내구성 있는 저장 위치를 정한다.

#### D3. 증분 수집 준비를 백필보다 먼저 한다

1. 기존 Outbox → Debezium → Kafka를 재사용한다. 새 검색 투영 소비자와 필요한 토픽을 확인한다.
   현재 커넥터가 보는 테이블은 `public.outbox_event`이므로, 커넥터를 재시작하거나 outbox 스냅샷을 다시 떠도 과거 업무 테이블의 모든 행이 자동 전송되지 않는다. 초기 데이터를 얻으려고 기존 커넥터/offset을 초기화하지 않는다. 원천 테이블 CDC를 새로 도입한다면 별도 계약·부하·중복 처리 설계가 필요하며 이번 백필의 기본 전제로 삼지 않는다.
2. 기존 업무 소비자의 offset을 되돌리지 않는다. 검색용 소비자 그룹을 분리하고 **토픽·파티션별 시작 offset/원천 변경 위치**를 기록한다.
3. 스냅샷을 만드는 동안 발생하는 변경을 보관할 수 있도록 Kafka retention/용량 또는 내구성 있는 버퍼를 확보한다. 백필 기간보다 짧은 보존으로 변경이 사라지면 완전성을 보장할 수 없다.
4. connector/task 정상, 실제 사건 도착, 검색 소비자 처리, DLT를 각각 확인한다. ‘41개 커넥터 RUNNING’만으로 이 단계 완료를 판정하지 않는다.
5. 주문·배송·재고의 생성뿐 아니라 수정·취소·삭제·권한 변경에 필요한 사건이 있는지 검증한다. 없으면 소유 서비스의 사건/스냅샷 계약을 보강한다.

**시작 offset을 먼저 기록했다는 것만으로 무손실이 자동 보장되지는 않는다.** 원천 스냅샷의 가시성, 트랜잭션 커밋, outbox 발행 지연, 사건 보존 기간, 버전 비교 규칙을 함께 설계해야 한다. snapshot과 변경 스트림의 경계가 어떻게 연결되는지 구현 전에 설명하고 경계 테스트를 만든다.

#### D4. 기존 데이터를 스냅샷으로 읽는다

- 소유 서비스가 일관된 스냅샷 또는 재현 가능한 버전/범위를 가진 배치 내보내기를 제공한다. 긴 트랜잭션·전체 테이블 잠금으로 업무를 막지 않도록 규모와 원천 부하를 측정한다.
- 여러 페이지를 읽는 동안 원천이 바뀌는 경우의 일관성 방식을 명시한다. 단순한 OFFSET 순회 중 삭제/삽입으로 행이 건너뛰어지지 않도록 안정된 키 커서와 경계 처리를 사용한다.
- Kafka 과거 사건만으로 현재 데이터를 재구성할 수 있으면 재생할 수 있지만, **보존 범위와 사건 내용이 충분함을 먼저 증명**한다. Outbox 테이블이 영구 이력이라고 가정하지 않는다.
- 업무 명령을 다시 실행해 사건을 만들지 않는다. 스냅샷 출력은 검색 적재용 스트림/파일/배치 입력으로 전달한다. 원래 도메인 토픽에 동일 업무 사건을 재발행해서 다른 업무 소비자를 자극하지 않는다.
- 기존 재발행 기능을 쓰는 경우에는 검색용 사건인지, 다른 소비자에 부작용이 없는지, 멱등성이 있는지 확인한다. MFC LOT 재발행은 준비된 적재 경로와 승인 범위가 확인된 뒤 실행한다.
- 내보내는 데이터는 검색 목적 필드·필요 ACL·버전으로 제한하고, 비밀값을 제외한다. 개인정보 원문을 작업 로그나 검증 보고서에 복사하지 않는다.

#### D5. 새 버전 ES 인덱스에 백필한다

- 먼저 매핑·분석기·필수 필드·권한·보존 규칙을 검증한다. 인덱스 이름은 설계로 정하며 예시 이름을 현행 운영 이름으로 기록하지 않는다.
- 안정적인 문서 ID로 bulk upsert하고, 개별 항목 실패를 확인한다. HTTP bulk 응답 자체의 성공만으로 모든 문서 성공을 집계하지 않는다.
- 체크포인트는 해당 범위가 ES에 적용되거나 재처리 가능한 실패 기록으로 안전하게 남은 이후 진행시킨다. 재시작 시 누락 없이 중복 처리할 수 있어야 한다.
- 상태 예시(제안): `PREPARED → SNAPSHOTTING → BULK_LOADING → CATCHING_UP → VALIDATING → READY → SWITCHED`, 별도 `PAUSED/FAILED`와 재개 위치.
- 최소 실행 기록 예시:

```text
runId / domain / targetIndex / schemaVersion
snapshotReference / sourceBoundary / sourceCursor
topicPartitionStartOffsets / appliedOffsets
readCount / writtenCount / excludedCount / failedCount
failureReferences / startedAt / lastCheckpointAt / status
```

- 실제 원천 수와 ES 문서 단위에 맞춰 수치를 해석한다. 고의 제외·중복 제거·퇴역·실패를 구분한다.
- pc3의 기존 상품 검색과 자원을 공유하므로 배치 크기·속도·동시성을 제한한다. heap/CPU/디스크/검색 지연·소비 lag가 정한 한도를 넘으면 일시 중지하고 재개 가능해야 한다.

#### D6. 백필과 변경분이 수렴하도록 한다

예: 스냅샷에서 주문 상태가 ‘상품 준비’였지만 백필 도중 ‘배송 완료’ 사건이 도착했다면, 최종 ES에는 ‘배송 완료’가 남아야 한다.

두 구현 방식 중 실제 환경에 맞는 방식을 선택하고 근거를 남긴다.

| 방식 | 요구 조건 |
|---|---|
| 스냅샷 적재 후 보관한 변경분 재생 | 변경 보존 용량·기간 확보, 스냅샷보다 오래된 사건이 상태를 되돌리지 않도록 버전 검사 |
| 스냅샷과 변경분을 동시에 upsert | 두 입력이 같은 ID·버전·필드 소유 규칙을 공유하고 삭제/부분 갱신까지 순서 안전해야 함 |

- `sourceVersion`은 해당 객체/필드의 소유 서비스에서 비교 가능한 값이어야 한다. 벽시계 시각이나 서로 다른 서비스 버전 숫자를 임의로 전역 순서로 쓰지 않는다.
- 여러 서비스의 필드가 한 문서에 있으면 **원천별 버전과 필드 소유권**으로 병합한다. 주문 사건이 배송 필드를 비우거나 오래된 상품명이 최신 주문 스냅샷을 덮지 않도록 한다.
- 삭제/비공개/권한 회수는 tombstone 또는 동등한 기록으로 처리한다. 늦은 백필·재시도가 삭제된 데이터나 권한을 되살리지 않도록 해당 버전 정보를 충분한 기간 유지한다.
- 권한이 불명확한 부분 문서는 공개하지 않는다. ACL을 갖춘 뒤 검색 가능 상태로 전환한다.
- 이벤트 내용만으로 전/후 상태를 수렴시킬 수 없으면 사건 계약을 고친다. 질의 시 업무 API로 재확인하는 우회를 넣지 않는다.
- 파티션별 목표 처리 위치를 정해 catch-up을 판정한다. 업무가 계속 발생하는 환경에서 ‘전체 lag가 영원히 0’을 기다리지 말고, 검증 기준점과 허용 지연을 명시한다. 전환 뒤에도 증분 소비는 계속한다.

#### D7. 의미 검색 대상만 임베딩한다

- 상품/정책/설명/상담 텍스트 등 의미 검색이 필요한 필드를 선택한다. 주문 ID·현재 상태·금액·재고량은 기본적으로 ES 구조화 조회 대상이다.
- 상품·문서에 유효한 기존 벡터가 있으면 재사용한다. 내용 해시·chunkId·모델 판·차원·ACL 연결을 확인한다.
- 백필된 텍스트 중 신규/변경/누락 대상만 embedding queue에 넣는다. 작업 우선순위와 rate를 설정해 pc2의 온라인 질문 임베딩·답 생성을 막지 않는다.
- 벡터 지연은 별도 상태로 기록한다. ES exact/filter 조회는 준비됐지만 의미 검색은 미준비일 수 있다. 이를 전체 데이터가 없는 상태와 혼동하지 않는다.
- 임베딩 캐시 hit 수와 벡터 실제 저장 성공은 분리한다. 삭제/권한 변경/구모델 벡터의 역방향 정리도 검증한다.

#### D8. 검증하고 alias를 전환한다

전환 전 최소 검증:

1. **집합 대조:** 원천 적격 ID ↔ ES ID. 누락·고아·의도적 제외를 구분한다. 설명되지 않은 차이가 있으면 READY로 표시하지 않는다.
2. **내용·버전:** 상태·금액·수량·관계 ID·원천 버전·시점을 비교한다. 수치 집계는 주문/행/LOT 등 동일 단위·동일 기준 시점으로 비교한다.
3. **ACL:** 다른 고객/센터/라이더의 exact·keyword·vector·aggregate 결과가 노출되지 않는다. 권한 회수 후 캐시와 검색 결과도 검증한다.
4. **변경 경계:** 백필 전후 생성·수정·취소·삭제, 중복·역순 사건, 처리 중 프로세스 재시작, 토픽 재생·DLT 복구를 검증한다.
5. **벡터:** 대상 chunkId/객체 버전과 활성 벡터의 모델·차원·존재를 비교한다. 건수만 같은 것을 완료로 보지 않는다.
6. **질의:** 기존 검색 회귀, 신규 업무 질문, 최신성 표시, 온라인 업무 조회 API 호출 0을 확인한다.
7. **운영성:** 소비 진척·실패·백필 체크포인트가 관측되고, 재개·롤백 절차가 실제로 재현 가능하다.

검증된 새 인덱스로 읽기 alias를 원자적으로 전환하고, 증분 쓰기 대상도 전환 절차와 일치하는지 확인한다. 이전 인덱스는 즉시 삭제하지 않는다. 롤백이 필요하면 이전 인덱스가 계속 갱신됐는지 확인하고, 뒤처져 있다면 복구/재생 후 되돌리는 절차를 둔다. 오래된 인덱스로 무조건 전환하는 것을 안전한 롤백으로 간주하지 않는다.

전환 후에도 원천↔ES↔벡터 대조와 증분 소비를 계속한다. 커넥터 가동 상태, ES 건수, embedding queue 비어 있음 중 하나만으로 전체 완료를 보고하지 않는다.

#### D9. 실행 결과 보고 양식

```text
대상 도메인 / 원천 버전·스냅샷 / 대상 인덱스 / 실행 ID
백필 대상·성공·의도적 제외·실패 수
원천↔ES 누락·고아·버전 불일치
임베딩 대상·재사용·신규 생성·미처리·실패 수
증분 소비 기준점·현재 진척·DLT·허용 지연 충족 여부
권한 검사·질의 회귀·업무 조회 API 호출 0 검증
alias 전환 여부·전환 시각·롤백 준비 상태
실제로 수행하지 않은 작업·미확인 항목·다음 단계
```

완료 정의: 해당 단계의 검색 범위에 대해 원천과 ES가 설명 가능한 상태로 수렴하고, 필요한 벡터가 유효하며, 증분 변경·삭제·권한 회수가 계속 반영되고, **업무 조회 API 없이** 정한 조회·신선도·권한 기준을 충족한다. ‘bulk 적재가 끝남’과 ‘업무 검색 전환 완료’를 분리해 보고한다.

### 단계 E — 통합 질문 진입점과 조회 전용 실행

- 진입점 서비스는 아직 미확정이다. rag-query 확장 또는 상위 검색 진입점 중 실제 책임·배포·자원·기존 ADR에 맞는 추천안을 정한다. 새 서비스 신설을 기본값으로 삼지 않는다.
- 의존성은 ES/벡터/모델/인증 등 검색 계층에 한정한다. 업무 조회 클라이언트를 각 도메인마다 붙이는 설계는 제외한다.
- 정확한 ID/범위 조회, 자연어 키워드, 의미 검색, 집계 질문을 분리한다. 명확한 ID 조회에 LLM 분류·생성을 강제하지 않는다.
- LLM이 임의의 ES DSL/인덱스를 실행하지 않게 허용 도메인·필드·연산·비용 범위로 질의를 검증한다.
- 도메인별 검색 결과를 합칠 때 ID 충돌을 방지한다. 상품·주문·문서의 BM25 점수/벡터 점수를 그대로 동일 척도로 비교하지 않는다.
- 새 문서 RAG의 SearchConfidenceEvaluator는 재사용 범위를 명시한다. 기존 coverage≥0.7, relGap≥0.1, cosine≥0.58은 문서 평가 결과다.
- 답변은 원천 타입·객체/근거 ID·유효 버전·반영 기준 시각·신선도 상태를 가진다. 문서 인용과 주문/재고의 구조화 근거를 구분한다.
- 조회 의도가 업무 실행이면 기존 업무 화면으로 안내할 수 있지만 자동으로 명령을 실행하지 않는다.

### 단계 F — 임베딩 관리 통합

- 상품과 문서의 **대상 선정·작업 상태·모델 판·캐시·재시도·누락 복구·완료 검증**을 공통 기준으로 관리한다.
- 상품 ES semanticVector와 문서 pgvector는 우선 별도 검색 어댑터로 사용할 수 있다. 저장소 일괄 이전·전량 재임베딩은 이번 결정에 포함되지 않는다.
- 주문 상태·가격·수량처럼 자주 바뀌는 값은 ES 구조화 필드로 조회한다. 값 변경마다 전체 문장을 다시 임베딩하는 설계는 피한다.
- 벡터 검색의 후보도 ACL을 적용해 검색한다. 구버전·삭제된 벡터는 ES의 현행 객체와 대조하고 배제한다. 후보 ID를 ES에서 검증하는 것은 업무 API 조회가 아니다.
- 사용자/센터/역할·권한 버전·데이터 버전을 고려해 캐시를 분리한다. 개인 응답을 다른 주체에게 재사용하지 않는다.

## 6. 신선도·권한·장애 처리

### 6.1 API 재조회 없이 최신성 다루기

업무별 허용 반영 지연과 재처리 정책을 정한다. ES `indexedAt`은 ‘방금 색인됨’을 뜻하며 원천이 최신이라는 증거는 아니다. 원천 버전, source time, partition별 소비 진척, 처리 backlog를 함께 본다. 데이터가 없을 때도 ‘실제 0건’과 ‘아직 미적재’를 구분할 수 있어야 한다.

응답 상태 이름 예시(설계 제안):

- `READY`: 정의한 최신성·권한·근거 기준을 충족한 결과.
- `INDEXING_DELAYED`: 원천 변경의 반영 지연/일부 데이터 미적재.
- `NO_MATCH`: 검색 가능한 범위에서 일치 자료 없음.
- `NEEDS_CLARIFICATION`: 주문·상품·기간 등 대상을 특정하지 못함.
- `UNAVAILABLE`: ES/벡터 등 필요한 검색 구성요소 장애.

ES가 오래됐다는 이유로 업무 API를 호출하지 않는다. 벡터가 충분해 보여도 현재 상태나 수량을 만들어 내지 않는다. 엄격하게 지금 시점의 확인이 필요한 경우에는 최신성 한계를 명시하고, 업무 실행 화면이 해당 서비스에서 검증하도록 한다.

### 6.2 접근 통제

- 인증 주체에 기반한 고객 본인/센터/역할/라이더 범위가 ES exact·BM25·aggregation·vector에 공통으로 적용되어야 한다.
- API의 기존 소유권 검증을 없애는 것이 아니라 **검색용 소유권·공개 범위 데이터**를 갖춘다. 이전 OPERATOR/CUSTOMER 인덱스 분리만으로 업무 데이터 접근을 허용하지 않는다.
- 권한 회수·배정 변경·고객 탈퇴·비공개·삭제의 검색 전파와 캐시 무효화 SLA를 정한다. 오래된 ACL이 노출을 허용할 수 있으면 차단하는 방식으로 처리한다.
- 비밀번호·토큰·서명키·계좌 인증 비밀 등은 말뭉치에서 제외한다. 운영 상태와 필요한 마스킹 식별 정보만 정해진 권한으로 다룬다.

### 6.3 장애와 롤백

- ES 장애는 업무 API fallback으로 감추지 않는다. 서비스 불가 또는 검증 가능한 제한된 검색 결과로 명시한다.
- 벡터/Ollama 장애는 ES 결과로 충분한 질문과 그렇지 않은 질문을 구분한다. 실패를 답변 불가/재고 0과 혼동하지 않는다.
- alias 롤백, 소비 중지/재개, 중복 재생, 임베딩 queue 제한을 실제 재현 가능한 절차로 남긴다.

## 7. 자원 예산과 단계별 수용 기준

pc3 ES와 pc2 Ollama를 공유하는 현재 배치를 기준으로 측정한다. 41개를 한 번에 전량 색인·임베딩하지 않는다.

| 대상 | 측정·결정할 항목 |
|---|---|
| ES | 기존 상품 검색 P50/P95/P99, heap/CPU/디스크, 신규 문서 수·크기·변경률, 보존·샤드·refresh 비용 |
| Kafka/투영 | 입력률·task 상태·파티션별 lag·처리 실패·DLT·재처리 소요 |
| Ollama | 질문 임베딩·답 생성·상품 보강·문서 적재의 대기/실행 시간, 동시성·우선순위 |
| pgvector | 활성/퇴역 벡터·캐시 규모, 차원·모델별 색인/조회 비용 |
| 백필 | batch/rate, 중단/재개, 기존 검색 영향, 전체 소요 추정 |

측정 전 임의의 숫자를 성공 기준으로 확정하지 않는다. 기준선·목표·중단 조건을 먼저 기록한다.

검증 시나리오:

1. **온라인 업무 조회 호출 0**: 주문/배송/재고/가격/콘텐츠 API에 호출이 발생하면 실패하는 격리 테스트와 trace/호출 계측으로 확인한다. 직접 호출뿐 아니라 search-service 등의 전이 호출도 검사한다. 인증·모델·검색 서비스 호출은 구분한다.
2. 업무 서비스 접근을 차단해도 ES에 적재된 자료는 권한과 최신성 기준 내에서 조회된다. 실제 운영 서비스 중단을 요구하는 테스트가 아니라 격리 환경의 검증이다.
3. 다른 고객·다른 센터·미배정 라이더의 exact/keyword/vector/aggregate 결과·캐시가 노출되지 않는다.
4. 생성·변경·취소·삭제·권한 회수, 역순·중복 사건, 백필 중 변경이 최종 ES 상태에 수렴한다.
5. 문서 부분 청크 누락과 상품 동일 해시+벡터 없음이 복구된다. 정상 데이터 재임베딩은 발생하지 않는다.
6. 오래된/누락/장애 상태를 실제 0건·정상 최신 상태와 구분한다. 모델이 숫자·금액·기간·정책을 지어내지 않는다.
7. 기존 상품 검색·문서 검색 회귀와 신규 업무 질문 정확성·지연을 분리 측정한다.
8. 임계값 조정은 새 dev 질문군으로 하고 별도 final로 검증한다. 기존 문서 final을 재튜닝 기준으로 반복 사용하지 않는다.

## 8. 단계별 산출물과 보고

| 순서 | 작업 | 결과물 |
|---|---|---|
| 1 | 운영 사실·정적 조사 통합 | 41개 연결표 갱신, 실제 누락/미연결/계약만 분리 |
| 2 | 복구 결함 및 온라인 호출 경계 확인 | Reconciler/SemanticEnricher 수정·테스트, 숨은 업무 API 의존 목록 |
| 3 | 책임 경계·검색 계약·적재 설계 | 진입점 추천, ES 문서/ACL/버전, 백필·증분·자원·롤백 계획 |
| 4 | 첫 백필·증분·질의 수직 기능 구현 | 제안: 기존 상품·문서는 재사용/복구하고, 주문 원천 스냅샷 → 새 ES 인덱스 → 변경분 수렴 → 본인 주문 조회를 연결. 재개·ACL·업무 조회 호출 0 검증 |
| 5 | 재고·배송·사건 연계 확대 | mfc-lots 단절 해소, 예약 변경 투영, 주문-배송-작업 관련 조회 |
| 6 | 나머지 카테고리 확대 | 41개 각각 완료/진행/미구현 원천/제외/후속 상태와 근거 |

첫 수직 기능은 제안이며 전체 목표를 세 카테고리로 축소하지 않는다. 전용 서비스가 없는 영역은 현행 임시 구현과 향후 원천을 구분한다. 기존 서비스 병합·운영 배포 등 미확정 결정은 자료와 추천안을 완성한 뒤 필요한 것만 질문한다.

진행 보고에는 (1) 달라진 사실, (2) 변경 코드/계약/투영, (3) 실제 실행한 테스트, (4) 현재 누락·지연·실패 수치, (5) 온라인 업무 조회 0 검증, (6) 다음 단계·미결을 적는다. 실행하지 않은 테스트나 배포를 완료로 표시하지 않는다.

## 9. 인수 시 보존할 기존 정책·규칙

- 기존 Assistant 통합 검토에서 지적된 ADR-0051의 고객/운영자 격리와 ADR-0097의 새 RAG 범위를 확인한다. 이 문서가 기존 ADR을 자동 폐기하지 않는다. 필요한 변경은 새 결정으로 기록한다.
- 기존 고객 상담의 회원 제한, 사용자별 호출 한도, 질문 원문 저장 안 함, 근거 부족 시 고객센터 안내, 주문 상태 표현 정책을 보존/변경 여부와 함께 명시한다. 현행 설정·최신 사용자 지시가 과거 문서보다 우선한다.
- 중지된 Assistant의 승인 구독·문서 수정 기능이 무엇을 담당했는지 확인한다. 코드가 남아 있다는 이유로 다시 켜거나 기능을 자동 이전하지 않는다.
- 문서 생성은 현재 직원 HYBRID에만 선택적으로 구현되어 있고, 고객 생성은 검증상 제한되어 있다. 통합한다고 고객 생성부터 켜지 않는다.
- 저장소 규칙: 서비스별 정본 소유, 타 서비스 DB 직접 JOIN 금지, 업무 로직 공통 라이브러리 금지, 요청 없는 원격 배포/운영 변경 금지. 무거운 테스트 전 가용 메모리 확인 규칙과 해당 작업 PC의 지침을 따른다.
- 이전 지시서의 업무 API 조합·정본 재확인 단계는 폐기한다. 아래 부록에 나오는 API 목록은 **현황 조사와 원천 기능 확인 자료**이며 통합 조회에서 호출하라는 지시가 아니다.

## 10. 부록 읽는 법

- 부록 A: 41개 카테고리별 실제 원천·API·사건·ES·임베딩 현황 및 **이번 ES 중심 처리 방향**.
- 부록 B: 현재 ES/벡터 저장소와 역할.
- 부록 C: 주요 코드 위치·관측·수정 대상. 이 파일만으로 결함과 경로 차이를 이해할 수 있고, 구현 시 자신의 체크아웃에서 비교한다.
- 부록 D: 서비스별 전체 추출 테이블·API operation·이벤트 참조. 미구현 계약과 API 구현 후보를 구분한다. 관심 서비스부터 선택적으로 읽을 수 있도록 나눈다.
- 원본 JSON이나 다른 MD를 가져오라는 링크는 없다. 표와 목록은 이 문서에 직접 포함한다. 모든 데이터는 코드 식별자/집계/설계 설명이며 고객 레코드·비밀값을 포함하지 않는다.



# 부록 A. 41개 카테고리 전체 연결표와 이번 처리 방향

아래의 API는 **현행 기능 조사 목록**이며 새 질문 경로에서 호출하는 대상 목록이 아니다. 일반 계약 경로에는 `/api/v1` prefix를 붙인다. 이벤트는 해당 서비스의 발행/소비 등 코드 참조를 확인한 대표 이름이다. 같은 테이블이 여러 카테고리에 등장할 수 있다. 현재 상태는 §2의 조사 시점 기준이다.

## A01. 상품 기준정보

담당 원천: product-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **product-service**: `base_product`, `product`, `sku`, `sku_barcode`, `sku_logistics_spec`, `product_version`, `category_node` |
| 현행 API | product-service: `GET /products` (구현 후보)<br>product-service: `GET /skus/{sku}` (구현 후보) |
| 대표 이벤트 참조 | product-service: `ProductVersionPublished`, `ProductSaleStateChanged`, `SkuIssued` |
| ES | products → products-v11 (일부 필드) |
| 임베딩 | 상품 텍스트 벡터 있음; 모든 SKU 필드는 아님 |
| 기존 새 RAG 연결 | 별도 |
| 현행 누락·단절 | 상품 ES/벡터는 search-service 경로. 신규 rag-query에는 상품 어댑터 없음. 전체 SKU·물류 규격·버전 이력은 products에 모두 수록되지 않음. |
| **이번 ES 중심 처리 방향** | **상품/SKU/카테고리 검색 필드와 권한·유효 버전을 ES에서 완결. 상품 벡터 재사용.** |

## A02. 상품 콘텐츠·표시정보

담당 원천: product-content-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **product-content-service**: `product_content`, `content_draft`, `content_image`, `content_image_variant` |
| 현행 API | product-content-service: `GET /product-contents/{productId}` (구현 후보)<br>product-content-service: `GET /product-contents` (구현 후보) |
| 대표 이벤트 참조 | product-content-service: `ProductContentPublished` |
| ES | products (게시 카드 API로 내용 보강) |
| 임베딩 | 이름·카테고리·태그·설명 앞 400자만 |
| 기존 새 RAG 연결 | 별도 |
| 현행 누락·단절 | 원산지·영양·알레르기는 ES 필드가 있지만 각각을 임베딩 입력으로 넣지 않음. 사진 원본·긴 설명 전체·콘텐츠 이력 검색은 미연결. |
| **이번 ES 중심 처리 방향** | **설명·표시정보·이미지 참조를 ES에 투영. 온라인 콘텐츠 API 보강 제거. 이미지 원문은 별도 추출 대상.** |

## A03. 가격·할인·쿠폰

담당 원천: pricing-service, promotion-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **pricing-service**: `price_version`, `price_quote`<br>**promotion-service**: `promotion`, `promotion_target`, `coupon`, `coupon_hold`, `sku_display_discount` |
| 현행 API | pricing-service: `GET /prices/{sku}` (구현 후보)<br>promotion-service: `GET /promotions` (구현 후보) |
| 대표 이벤트 참조 | pricing-service: `PriceVersionEffective`<br>promotion-service: `SkuDisplayDiscountChanged`, `CouponIssued` |
| ES | sku-prices; sku-discounts; products.basePrice |
| 임베딩 | 가격·개인 쿠폰 전용 없음 |
| 기존 새 RAG 연결 | 부분/미연결 |
| 현행 누락·단절 | 표시 가격·할인만 ES 연결. 본인 쿠폰·점유·실결제 견적·과거 가격을 신규 RAG가 조회하지 않음. |
| **이번 ES 중심 처리 방향** | **효력 기간별 가격·할인·본인 쿠폰을 ES 구조화 모델로 조회. 사용/결제 확정은 기존 업무 실행 영역.** |

## A04. 전시·탐색·검색

담당 원천: storefront-service, search-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **storefront-service**: `layout_draft`, `layout_version`, `banner_image`, `product_ranking_signal` |
| 현행 API | storefront-service: `GET /storefront/home` (구현 후보)<br>search-service: `GET /search/products` (구현 후보)<br>search-service: `GET /search/suggestions` (구현 후보) |
| 대표 이벤트 참조 | storefront-service: `ProductRankingSignalsChanged` |
| ES | products; search-recent; search-log; search-terms; search-synonym-rules |
| 임베딩 | 상품만; 검색 이력·배너 전용 없음 |
| 기존 새 RAG 연결 | 별도 |
| 현행 누락·단절 | 상품 순위 신호는 ES 반영. 진열 전체·개인 검색 이력·동의어 관리·화면 구성은 신규 RAG 미연결. |
| **이번 ES 중심 처리 방향** | **진열·탐색 필드·개인 검색 이력의 필요 범위를 ES로 구성. 기존 검색 API의 전이 호출 분리.** |

## A05. 고객 계정·프로필

담당 원천: customer-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **customer-service**: `customer`, `customer_address`, `shopping_context`, `customer_identity`, `customer_consent`, `customer_withdrawal` |
| 현행 API | customer-service: `GET /me` (구현 후보)<br>customer-service: `GET /customers/{customerId}` (구현 후보)<br>customer-service: `GET /me/addresses` (구현 후보) |
| 대표 이벤트 참조 | customer-service: `CustomerConsentChanged`, `CustomerIdentityVerified`, `CustomerWithdrawalCompleted` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 고객 검색·본인 조회 API는 있으나 ES projection/신규 RAG 고객 어댑터 없음. customer_profile은 V4에서 customer로 변경됨. |
| **이번 ES 중심 처리 방향** | **권한이 허용된 고객 요약·주소 식별·계정 상태만 projection. 개인 원문 범위를 명확히 제한.** |

## A06. 장바구니·관심 상품

담당 원천: cart-service, customer-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cart-service**: `cart`, `cart_item`, `cart_merge`<br>**customer-service**: `customer_wishlist_item` |
| 현행 API | cart-service: `GET /carts/{cartId}` (구현 후보)<br>customer-service: `GET /me/wishlist-items` (구현 후보) |
| 대표 이벤트 참조 | cart-service: `CartItemChangeApplied` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 개인 장바구니·찜 API를 신규 RAG가 호출하지 않음. 상품 색인이 있다는 것과 개인 목록 연결은 별개. |
| **이번 ES 중심 처리 방향** | **고객별 장바구니·찜 projection. 검색 가용성과 업무 실행의 장바구니 정본은 구분.** |

## A07. 주문·주문행

담당 원천: order-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **order-service**: `order_draft`, `customer_order`, `customer_order_line`, `customer_order_shipping`, `order_delivery`, `order_fulfillment_fact` |
| 현행 API | order-service: `GET /orders` (구현 후보)<br>order-service: `GET /orders/{orderId}` (구현 후보)<br>order-service: `GET /orders/lookups` (구현 후보) |
| 대표 이벤트 참조 | order-service: `OrderConfirmed`, `OrderCancelled`, `OrderCompleted` |
| ES | 주문 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 기존 상담만 |
| 현행 누락·단절 | customer-assistant의 OrderClient가 본인 주문 API 호출. 신규 rag-query에는 없음. 주문 이벤트 일부를 판매 랭킹에 쓰는 것은 주문 전체 색인이 아님. |
| **이번 ES 중심 처리 방향** | **주문/행/거래 당시 스냅샷·상태·관련 ID를 ES로 투영. OrderClient 온라인 이식 제외.** |

## A08. 결제·환불 거래

담당 원천: payment-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **payment-service**: `payment_attempt`, `payment_cancel`, `payment_event_log`, `payment_inquiry`, `toss_webhook_event` |
| 현행 API | payment-service: `GET /internal/payments/{paymentAttemptId}` (구현 후보) |
| 대표 이벤트 참조 | payment-service: `PaymentApproved`, `PaymentFailed`, `PaymentResultUnknown`, `RefundResult` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 거래·환불·대사 API/사건은 존재. 신규 RAG 결제 조회와 검색 모델 없음. |
| **이번 ES 중심 처리 방향** | **권한별 결제/환불 상태·금액·거래 참조를 ES로 투영. PG 비밀 제외, 결제 실행 제외.** |

## A09. 취소·반품·교환

담당 원천: claim-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **claim-service**: `claim`, `claim_line`, `refund_intent`, `return_fee`, `return_pickup`, `return_fact` |
| 현행 API | claim-service: `GET /claims` (구현 후보)<br>claim-service: `GET /claims/{claimId}` (구현 후보) |
| 대표 이벤트 참조 | claim-service: `ClaimOpened`, `CancellationRequested`, `RefundIntentCreated`, `ReturnPickupRequested` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 반품 정책 문서는 검색돼도 개별 고객의 클레임·회수·환불 상태는 신규 RAG에 연결되지 않음. |
| **이번 ES 중심 처리 방향** | **클레임/회수/검수/환불 의도와 사실을 ES에 구분 투영. 정책 문서와 연결하되 실제 판정 실행과 구분.** |

## A10. 리뷰·고객 평가

담당 원천: review-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **review-service**: `review`, `review_photo`, `review_eligibility`, `review_helpful`, `review_report` |
| 현행 API | review-service: `GET /reviews/{reviewId}` (구현 후보) |
| 대표 이벤트 참조 | review-service: `ReviewPublished`, `ReviewDeleted` |
| ES | products에 평점·리뷰 수 등 집계만 |
| 임베딩 | 리뷰 본문 전용 없음 |
| 기존 새 RAG 연결 | 부분/미연결 |
| 현행 누락·단절 | 집계 신호는 product-content/storefront를 거쳐 상품 검색에 사용. 리뷰 본문·신고·도움됨·사진 검색 경로는 없음. |
| **이번 ES 중심 처리 방향** | **공개 리뷰 본문·집계와 운영자 신고 정보를 권한 분리해 색인. 리뷰 사진은 메타데이터/추출 대상으로 분리.** |

## A11. 센터 기준정보

담당 원천: center-master-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **center-master-service**: `center`, `center_timetable`, `approval_application` |
| 현행 API | center-master-service: `GET /centers` (구현 후보)<br>center-master-service: `GET /centers/{centerId}` (구현 후보) |
| 대표 이벤트 참조 | center-master-service: `CenterMasterChanged`, `CenterCalendarChanged` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 센터 정보·영업 시간·공급 관계를 신규 RAG가 조회하지 않음. 상품의 carriedMfcIds는 센터 마스터 전체가 아님. |
| **이번 ES 중심 처리 방향** | **센터·운영 캘린더·관계 마스터를 ES 투영해 이름 보강 API 없이 사용.** |

## A12. 센터 공간·설비

담당 원천: cdc-location-service, mfc-location-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cdc-location-service**: `location`, `space_reservation`, `dock_reservation`<br>**mfc-location-service**: `location`, `location_state_change` |
| 현행 API | cdc-location-service: `GET /cdcs/{cdcId}/locations` (구현 후보)<br>mfc-location-service: `GET /locations` (구현 후보) |
| 대표 이벤트 참조 | cdc-location-service: `LocStateChanged`<br>mfc-location-service: `MfcLocationStateChanged` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 로케이션·공간 예약은 DB/API에 있음. 도면·좌표·공간 가용과 신규 RAG 연결 없음. |
| **이번 ES 중심 처리 방향** | **로케이션/설비/용량·상태를 ES로 투영. 공간 점유 시점과 마스터를 구분.** |

## A13. 재고·LOT·수불 원장

담당 원천: cdc-inventory-service, mfc-inventory-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cdc-inventory-service**: `stock_lot`, `stock_balance`, `allocation`, `transit`, `inventory_commit`<br>**mfc-inventory-service**: `stock_lot`, `stock_unit`, `stock_ledger_entry`, `reservation`, `center_sku_handling` |
| 현행 API | mfc-inventory-service: `GET /mfcs/{mfcId}/stock-units` (구현 후보)<br>mfc-inventory-service: `GET /mfcs/{mfcId}/stock-ledger` (구현 후보)<br>mfc-inventory-service: `POST /internal/lot-stock-republications` (구현 후보) |
| 대표 이벤트 참조 | mfc-inventory-service: `MfcLotStockChanged`, `SkuHandlingChanged`, `InventorySnapshotPublished`<br>cdc-inventory-service: `TransferDeparted` |
| ES | sku-handlings / products.carriedMfcIds만; mfc-lots는 요청서만 |
| 임베딩 | 재고 전용 없음 |
| 기존 새 RAG 연결 | 경로 단절 |
| 현행 누락·단절 | MfcLotStockChanged 발행·재발행 구현은 있음. Logstash 구독·mfc-lots 매핑·검색 API 없음. 재고량은 상품 검색 시 가용 API 보강이지 ES 재고 원장 아님. |
| **이번 ES 중심 처리 방향** | **mfc-lots 투영 구현. 예약 변동을 포함한 수량 사건 보완. 현재 수량 질문은 반영 시점과 함께 ES 조회.** |

## A14. 입고·수령·적치

담당 원천: cdc-inbound-service, mfc-inbound-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cdc-inbound-service**: `putaway_task`, `work_result`, `replenishment_check`<br>**mfc-inbound-service**: `inbound_promise`, `promise_receipt`, `inbound_task`, `inbound_task_execution`, `return_receipt` |
| 현행 API | cdc-inbound-service: `GET /cdcs/{cdcId}/putaway-tasks` (구현 후보)<br>mfc-inbound-service: `GET /inbound-promises` (구현 후보)<br>mfc-inbound-service: `GET /inbound-tasks` (구현 후보) |
| 대표 이벤트 참조 | mfc-inbound-service: `InboundArrivalRecorded`, `ReceiptDiscrepancyReported`, `ReturnItemReceived` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 입고 진행·검수·적치 API 미연결. CDC inbound에는 계약상 일부 사건을 발행하는 main Java 문자열 참조를 찾지 못함. |
| **이번 ES 중심 처리 방향** | **입고/검수/적치 상태·원인·관계 ID를 투영. 미구현 ASN을 현행 데이터로 가정하지 않음.** |

## A15. 출고·피킹·패킹·인계

담당 원천: cdc-outbound-service, mfc-fulfillment-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cdc-outbound-service**: `transfer`, `wave`, `task`, `lpn`, `lpn_content`, `departure`<br>**mfc-fulfillment-service**: `work_order`, `shipment`, `task`, `package`, `package_handover` |
| 현행 API | cdc-outbound-service: `GET /cdcs/{cdcId}/waves` (구현 후보)<br>mfc-fulfillment-service: `GET /internal/work-orders/{fulfillmentId}` (구현 후보) |
| 대표 이벤트 참조 | cdc-outbound-service: `WaveStateChanged`, `TransferShipmentManifestIssued`<br>mfc-fulfillment-service: `PreparationStarted`, `PackingFinished`, `PackageHandedOver` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 작업 지연·결품·인계 원인을 찾을 작업/주문/배송 관계 조회가 신규 RAG에 없음. |
| **이번 ES 중심 처리 방향** | **출고·피킹·패킹·인계 사실과 변경 이력 projection. 주문/배송 지연 관련 질의가 가능한 ID 연결.** |

## A16. 작업 인력·처리 여력

담당 원천: mfc-capacity-service, cdc-outbound-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **mfc-capacity-service**: `mfc_worker`, `mfc_worker_duty`, `mfc_worker_qualification`, `capacity_hold`, `task_assignment`, `assignment_plan`<br>**cdc-outbound-service**: `shift_template`, `staffing_plan`, `shift_assignment` |
| 현행 API | mfc-capacity-service: `GET /mfcs/{mfcId}/workers` (구현 후보)<br>mfc-capacity-service: `GET /assignments` (구현 후보) |
| 대표 이벤트 참조 | mfc-capacity-service: `AssignmentPublished`, `AssignmentReleased`, `CapacityReduced` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | MFC 여력·작업 배정 외에 CDC 출고 인력 테이블도 존재. 센터 권한을 가진 통합 조회 어댑터 없음. |
| **이번 ES 중심 처리 방향** | **작업자·배정·근무·여력·예약을 센터별 ES 검색 모델로 구성. 권한·민감정보 최소화.** |

## A17. 품질·격리·폐기

담당 원천: cdc-quality-service, mfc-quality-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **cdc-quality-service**: `quality_hold`, `disposal`, `recall`, `recall_lot`, `operation_restriction`<br>**mfc-quality-service**: `quality_decision`, `disposal_approval`, `return_inspection`, `quality_incident`, `quality_evidence_photo` |
| 현행 API | cdc-quality-service: `GET /cdc-recalls` (구현 후보)<br>mfc-quality-service: `GET /return-inspections` (구현 후보) |
| 대표 이벤트 참조 | cdc-quality-service: `RecallIssued`, `OperationRestrictionApplied`<br>mfc-quality-service: `QualityDecisionMade`, `DisposalApproved`, `QualityIncidentImpactAssessed` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | CDC 리콜은 현재 코드에 구현되어 있음(옛 service-map 설명보다 진행됨). 품질 사건·LOT·증빙 연계 검색은 없음. |
| **이번 ES 중심 처리 방향** | **품질 판정/격리/리콜/폐기와 영향 LOT 투영. 상태 조회와 품질 실행 권한 분리.** |

## A18. 수요예측·보충·배분

담당 원천: mfc-inbound-service, mfc-inventory-service, demand-planning-service, replenishment-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **mfc-inbound-service**: `handover_sale_daily`, `supply_policy`, `supply_request`, `supply_request_transfer`<br>**mfc-inventory-service**: `low_stock_basis`, `replenishment_policy` |
| 현행 API | mfc-inbound-service: `GET /supply-recommendations` (구현 후보)<br>mfc-inbound-service: `GET /supply-requests` (구현 후보)<br>demand-planning-service: `GET /forecasts` (모듈 없음)<br>replenishment-service: `GET /recommendations` (모듈 없음) |
| 대표 이벤트 참조 | mfc-inbound-service: `SupplyRequestSubmitted` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 일부 구현/미연결 |
| 현행 누락·단절 | 전용 demand-planning/replenishment 서비스 모듈 없음. 현재 실적 집계·추천·공급요청은 MFC 임시 구현. 계획상 전용 API를 운영 API로 간주하면 안 됨. |
| **이번 ES 중심 처리 방향** | **현재 MFC 임시 구현의 추천·요청·실적을 먼저 투영. 전용 SCM/예측 서비스는 미구현 원천으로 대기.** |

## A19. 공급사·구매조달

담당 원천: supplier-service, procurement-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | 구현 모듈/DDL 없음 (계약만) |
| 현행 API | supplier-service: `GET /suppliers` (모듈 없음)<br>procurement-service: `GET /purchase-orders/{purchaseOrderId}` (모듈 없음) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 없음 |
| 임베딩 | 없음 |
| 기존 새 RAG 연결 | 계약만 |
| 현행 누락·단절 | supplier/procurement 모듈·업무 DDL 없음. 공급사·구매발주·ASN API 계약이 있으나 현재 적재할 구현 원천은 미확인. |
| **이번 ES 중심 처리 방향** | **원천 구현 전까지 계약만/후속으로 유지. 가상의 공급사·구매발주 데이터를 만들어 채우지 않음.** |

## A20. 간선 차량·기사·운송사

담당 원천: fleet-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **fleet-service**: `carrier`, `vehicle`, `driver`, `fleet_reservation` |
| 현행 API | fleet-service: `GET /vehicles` (구현 후보)<br>fleet-service: `GET /drivers` (구현 후보)<br>fleet-service: `GET /carriers` (구현 후보) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | DB·API 구현 있음. fleet 사건 계약에 대응하는 main Java 문자열 참조 없음. 신규 RAG 조회·색인 없음. |
| **이번 ES 중심 처리 방향** | **차량·기사·운송사·예약의 조회용 projection, 민감 필드 권한 적용.** |

## A21. 간선 운송 계획·수행

담당 원천: transport-planning-service, transport-execution-service, transport-routing-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **transport-planning-service**: `route`, `route_stop`, `transport_request`, `transport_order`<br>**transport-execution-service**: `trip`, `trip_stop`, `trip_event`, `handover`, `trip_incident` |
| 현행 API | transport-planning-service: `GET /cdcs/{cdcId}/transport-orders` (구현 후보)<br>transport-execution-service: `GET /trips/{tripId}` (구현 후보) |
| 대표 이벤트 참조 | transport-execution-service: `StopArrived` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 일부 구현/미연결 |
| 현행 누락·단절 | 계획·운행은 구현되어 있고 별도 transport-routing 모듈은 없음. 문서에 나열된 모든 운송 사건의 발행을 확인한 것은 아님. 신규 RAG 운행 조회 없음. |
| **이번 ES 중심 처리 방향** | **현재 운송 계획·실행·정차·사건을 ES 투영. 없는 transport-routing 모듈 호출 금지.** |

## A22. 콜드체인·온도 관측

담당 원천: cold-chain-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | 구현 모듈/DDL 없음 (계약만) |
| 현행 API | cold-chain-service: `POST /internal/temperature-readings` (모듈 없음)<br>cold-chain-service: `GET /excursions` (모듈 없음) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 없음 |
| 임베딩 | 없음 |
| 기존 새 RAG 연결 | 계약만 |
| 현행 누락·단절 | cold-chain 모듈·DDL 없음. TemperatureExcursion 등 계약을 실제 센서 수집/발행 구현으로 볼 수 없음. |
| **이번 ES 중심 처리 방향** | **원천 수집 구현 전까지 미구현. 향후 온도 원본 보존·검색 요약·이탈 사건의 비용을 분리 설계.** |

## A23. 배송 권역·가능 조건·슬롯

담당 원천: delivery-serviceability-service, delivery-capacity-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **delivery-serviceability-service**: `mapping_version`, `mapping_zone`, `serviceability_check`<br>**delivery-capacity-service**: `slot_hold`, `slot_lock`, `slot_hold_command` |
| 현행 API | delivery-serviceability-service: `POST /serviceability-checks` (구현 후보)<br>delivery-capacity-service: `GET /slots` (구현 후보) |
| 대표 이벤트 참조 | delivery-serviceability-service: `ServiceabilityVersionApplied`<br>delivery-capacity-service: `SlotCapacityReduced` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 주소 판정·권역·슬롯 API 있음. 정원 등 일부 정의는 설정 원천이므로 DB 표만으로 전수 목록이 되지 않음. 신규 RAG 미연결. |
| **이번 ES 중심 처리 방향** | **권역·센터 매핑·슬롯/점유를 ES에 투영. 주소 입력 정규화의 외부 연동 경계는 별도 명시하고 업무 조회 우회 금지.** |

## A24. 라이더 신원·활동·자격

담당 원천: rider-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **rider-service**: `rider`, `rider_delivery_area`, `rider_consent`, `rider_restriction_history`, `rider_duty_segment`, `rider_appeal` |
| 현행 API | rider-service: `GET /riders` (구현 후보)<br>rider-service: `GET /riders/{riderId}` (구현 후보) |
| 대표 이벤트 참조 | rider-service: `RiderStateChanged`, `RiderRestricted`, `RiderWithdrawn` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 라이더 검색·개인정보 열람 API는 있지만 신규 RAG 어댑터 없음. PII 공개 범위는 기존 서비스 검증을 유지해야 함. |
| **이번 ES 중심 처리 방향** | **라이더 자격·활동·제한 상태 projection. 본인/운영 역할 범위와 권한 회수 전파 적용.** |

## A25. 배차·배송·회수 수행

담당 원천: delivery-dispatch-service, delivery-execution-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **delivery-dispatch-service**: `delivery`, `dispatch_attempt`, `dispatch_offer`<br>**delivery-execution-service**: `execution_delivery`, `execution_history`, `package_handover`, `help_request` |
| 현행 API | delivery-execution-service: `GET /deliveries/{deliveryId}` (구현 후보)<br>delivery-execution-service: `GET /deliveries` (구현 후보) |
| 대표 이벤트 참조 | delivery-dispatch-service: `DeliveryAssigned`, `DispatchFailed`<br>delivery-execution-service: `DeliveryCompleted`, `ReturnDelivered` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 기존 고객 상담의 주문 요약과 별개로 배차/배송/회수 상세는 신규 RAG에 없음. |
| **이번 ES 중심 처리 방향** | **배차·배송·회수 상태·사건을 ES로 구성. 주문 관련 근거는 projection 간 관계로 조합.** |

## A26. 위치·이동·도착 예측

담당 원천: delivery-tracking-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **delivery-tracking-service**: `rider_location_point`, `rider_latest_location`, `rider_active_delivery`, `rider_signal`, `delivery_progress` |
| 현행 API | delivery-tracking-service: `GET /deliveries/{deliveryId}/eta` (구현 후보)<br>delivery-tracking-service: `GET /rider-locations` (구현 후보) |
| 대표 이벤트 참조 | delivery-tracking-service: `DeliveryEtaUpdated`, `RiderLocationStale` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 위치·ETA·스트림 API를 신규 RAG가 사용하지 않음. 위치·고빈도 시계열을 문서 청킹으로 수집하는 구현도 없음. |
| **이번 ES 중심 처리 방향** | **최신 위치/ETA·필요 요약을 ES로 투영. 전체 GPS 장기 이력은 보존·비용 정책 후 결정.** |

## A27. 라이더 수입·정산·보상

담당 원천: delivery-execution-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **delivery-execution-service**: `rider_earning`, `earning_adjustment`, `rider_payout_result`, `rider_compensation`, `rider_deduction`, `rider_payout_rollover` |
| 현행 API | delivery-execution-service: `GET /rider-earnings` (구현 후보)<br>delivery-execution-service: `GET /rider-payouts` (구현 후보)<br>delivery-execution-service: `GET /riders/me/earnings` (구현 후보) |
| 대표 이벤트 참조 | delivery-execution-service: `RiderEarningRecorded`, `RiderDeductionConfirmed`, `RiderPayoutEscalated` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 실제 정산 관련 표·API가 존재. 신규 RAG의 본인 수입/권한별 정산 조회 경로 없음. |
| **이번 ES 중심 처리 방향** | **수입·지급·공제·이월·보상 사실을 ES로 조회. 지급/공제 결정과 조회 결과를 구분.** |

## A28. 직원·조직·고용

담당 원천: hr-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **hr-service**: `employee`, `hq_department`, `employee_change`, `provisioning`, `requested_grant` |
| 현행 API | hr-service: `GET /hr/employees` (구현 후보)<br>hr-service: `GET /hr/employees/{operatorId}` (구현 후보) |
| 대표 이벤트 참조 | hr-service: `EmployeeRegistered`, `EmployeeAffiliationChanged`, `EmployeeLeft` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 직원·조직 검색·계정 발급 진행 API는 있음. RAG의 직원 정책 문서와 직원별 인사 사실은 별개. |
| **이번 ES 중심 처리 방향** | **직원·조직·재직 상태의 허용된 검색 사본. 고용 정보에 역할·센터 범위 적용.** |

## A29. 인증·접근권한

담당 원천: auth-service, employee-auth-service, rider-auth-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **auth-service**: `auth_session`, `refresh_token`, `social_identity`<br>**employee-auth-service**: `employee_account`, `employee_grant`, `employee_session`<br>**rider-auth-service**: `rider_account`, `rider_session` |
| 현행 API | employee-auth-service: `GET /employee-auth/logins` (구현 후보)<br>rider-auth-service: `POST /rider-auth/logouts` (구현 후보) |
| 대표 이벤트 참조 | employee-auth-service: `GrantApplied`, `GrantEnded`, `SubjectBlocked`<br>rider-auth-service: `RiderAuthenticated` |
| ES | 전용 적재 없음 |
| 임베딩 | 비밀값은 대상 제외 |
| 기존 새 RAG 연결 | 권한만 사용 |
| 현행 누락·단절 | 신규 RAG는 토큰 OPERATOR/CUSTOMER 구분만 사용. 업무별 본인·센터·역할 필터와 권한 조회 도구 없음. 세션/토큰/키 원문을 말뭉치에 넣으면 안 됨. auth.operator_account는 옛 DDL 잔존과 현행 소유를 구분. |
| **이번 ES 중심 처리 방향** | **인증 검증 유지. 권한·범위·차단 버전은 검색 정책에 반영. 토큰·세션 비밀·서명키 원문 색인 제외.** |

## A30. 승인·정책 변경

담당 원천: approval-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **approval-service**: `change_request`, `approval`, `approval_decision`, `application_receipt`, `approval_ref_use` |
| 현행 API | approval-service: `GET /approvals` (구현 후보)<br>approval-service: `GET /change-requests/{changeRequestId}` (구현 후보) |
| 대표 이벤트 참조 | approval-service: `ApprovalDecided`, `ChangeRequestSubmitted`, `ApplicationReceiptRecorded` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 승인 사건은 여러 업무에 반영되지만 승인 원장·처리 현황 자체의 신규 RAG 검색 경로는 없음. |
| **이번 ES 중심 처리 방향** | **승인 요청·결정·반영 상태를 ES 투영. 승인 문서 검색과 승인 실행 분리.** |

## A31. 고객상담·운영 사건

담당 원천: case-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **case-service**: `case_record`, `case_history`, `cs_inquiry`, `cs_inquiry_reply`, `case_obligation`, `case_action_request`, `case_note`, `shift_handover` |
| 현행 API | case-service: `GET /cases` (구현 후보)<br>case-service: `GET /cases/{caseId}` (구현 후보) |
| 대표 이벤트 참조 | case-service: `CaseOpened`, `CaseClosed`, `ObligationCreated`, `InquiryAnswered` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 상담 스크립트 문서는 RAG 대상일 수 있지만 실제 문의·답변·사건·의무·인수인계는 별도 DB이고 검색 미연결. |
| **이번 ES 중심 처리 방향** | **상담·사건·의무·조치·인수인계 projection. 개인정보 범위와 업무 관련 근거 연결.** |

## A32. 알림·메시지 전달

담당 원천: notification-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **notification-service**: `notification`, `push_token`, `review_request`, `rider_notice`, `pending_refund_result` |
| 현행 API | notification-service: `GET /me/notifications` (구현 후보)<br>notification-service: `GET /me/notifications/{notificationId}` (구현 후보) |
| 대표 이벤트 참조 | notification-service: `OrderConfirmed`, `DispatchOfferSent`, `InquiryAnswered` |
| ES | 전용 적재 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 여기에 적은 사건은 알림 소비 입력. 알림 자체를 ES에 적재하거나 신규 RAG가 발송/읽음 현황을 조회하는 경로 없음. |
| **이번 ES 중심 처리 방향** | **알림 내용·발송/읽음 현황을 허용 주체별 ES에 투영. 푸시 토큰 원문 제외.** |

## A33. 감사·변경 추적

담당 원천: audit-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **audit-service**: `pii_access_log` |
| 현행 API | audit-service: `GET /pii-access-logs` (구현 후보)<br>audit-service: `GET /audit-entries` (미구현·501) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 업무 감사 전용 없음; 애플리케이션 로그는 별개 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 일부 구현/미연결 |
| 현행 누락·단절 | PII 열람 기록은 구현. AuditEntriesController는 빈 클래스이며 InternalController의 일반 감사 기록 메서드는 미구현(default 501); audit_entry DDL 없음. 모든 감사 원장이 구현됐다고 볼 수 없음. |
| **이번 ES 중심 처리 방향** | **구현된 PII 열람 감사부터 제한된 검색 모델 검토. 미구현 일반 감사 원장은 후속으로 명시.** |

## A34. 업무 지식·정책 문서

담당 원천: integration-service, chunking-service, embedding-service, ai-assistant-service, customer-assistant-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **ai-assistant-service**: `knowledge_document`, `knowledge_document_version`, `knowledge_draft`, `doc_chunk`<br>**customer-assistant-service**: `knowledge_document`, `faq_entry`, `doc_chunk`<br>**embedding-service**: `chunk_vector`, `embedding_cache` |
| 현행 API | chunking-service: `POST /internal/documents` (구현 후보)<br>embedding-service: `POST /internal/embedding-jobs` (구현 후보)<br>rag-query-service: `POST /rag-searches` (구현 후보) |
| 대표 이벤트 참조 | ai-assistant-service: `ApprovalDecided`<br>customer-assistant-service: `ApprovalDecided` |
| ES | rag-operator / rag-customer → 기본 생성 v2 |
| 임베딩 | 새 pgvector + 기존 Assistant별 벡터 |
| 기존 새 RAG 연결 | 직접(범위 제한) |
| 현행 누락·단절 | 새 입력은 지정 GitHub 경로 .md만. 기존 Assistant DB 문서·FAQ를 새 ES로 동기화하는 어댑터 없음. 원본 내용이 GitHub에도 중복 존재할 수 있으므로 실제 문서 누락은 ID/해시 대조 필요. |
| **이번 ES 중심 처리 방향** | **새 문서 RAG 유지·복구 개선. 기존 DB 문서와 GitHub 원문을 대조 후 정본·중복·백필 결정.** |

## A35. 기술·개발·운영 문서

담당 원천: integration-service, chunking-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | 파일·설정·외부 저장소; 부록 C 참조 |
| 현행 API | integration-service: `POST /internal/docs-webhook` (Integration HTTP 구현) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 저장소 전체 자동 적재 없음 |
| 임베딩 | 허용 RAG 경로에 별도 편입된 문서만 가능 |
| 기존 새 RAG 연결 | 부분/미연결 |
| 현행 누락·단절 | backend docs/ADR/API 계약·소스 전체를 읽는 연결 없음. operator/** 등의 허용 경로에 들어간 Markdown만 가능; README·PDF·소스 파일은 기본 제외. |
| **이번 ES 중심 처리 방향** | **허용 기술 문서를 명시 목록으로 추출·색인. 저장소 코드·설정 비밀을 무차별 청킹하지 않음.** |

## A36. 이미지·첨부·증빙 파일

담당 원천: product-content-service, review-service, case-service, delivery-execution-service, mfc-quality-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **product-content-service**: `content_image`, `content_image_variant`<br>**review-service**: `review_photo`<br>**case-service**: `inquiry_photo`<br>**delivery-execution-service**: `evidence_photo`, `photo_upload`<br>**mfc-quality-service**: `quality_evidence_photo` |
| 현행 API | delivery-execution-service: `GET /deliveries/{deliveryId}/delivery-proof` (구현 후보)<br>delivery-execution-service: `GET /deliveries/{deliveryId}/evidence-photos/{photoRef}` (구현 후보) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | products.imageUrl 등 참조만; 파일 본문 색인 없음 |
| 임베딩 | OCR·이미지 임베딩 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 객체 저장소 + 소유 DB의 메타데이터. 이미지 URL이 ES에 있어도 이미지 내용이 검색/임베딩된 것은 아님. 파일 추출·OCR→RAG 경로 없음. |
| **이번 ES 중심 처리 방향** | **파일 메타데이터/허용 추출 텍스트를 ES에 적재. 사진·PDF 내용 추출/OCR은 현재 미구현으로 관리.** |

## A37. 검색·AI 파생 데이터

담당 원천: search-service, embedding-service, rag-query-service, ai-assistant-service, customer-assistant-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **embedding-service**: `chunk_vector`, `embedding_cache`<br>**ai-assistant-service**: `policy_answer`, `chat_session`, `index_snapshot`<br>**customer-assistant-service**: `customer_answer`, `faq_feedback`, `index_snapshot` |
| 현행 API | embedding-service: `POST /internal/vector-searches` (구현 후보)<br>rag-query-service: `POST /internal/rag-searches` (구현 후보)<br>ai-assistant-service: `GET /assistant/question-history` (구현 후보) |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | products.semanticVector; rag-*; search-* |
| 임베딩 | 상품 ES / 새 pgvector / 기존 Assistant DB로 분리 |
| 기존 새 RAG 연결 | 직접(문서만) |
| 현행 누락·단절 | 새 RAG는 문서 벡터만 사용. 상품 벡터·기존 답변 이력·평가 결과를 통합 검색하지 않음. rag-query 자체 DB 없음. |
| **이번 ES 중심 처리 방향** | **상품/문서 임베딩 작업·판·누락 관리 통합. 개인 답변/이력은 별도 권한·보존 기준으로 연결.** |

## A38. 이벤트·연동·처리 상태

담당 원천: order-orchestration-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **order-orchestration-service**: `checkout_saga`, `saga_step`, `saga_compensation`, `fulfillment_saga`, `cancellation_saga`, `saga_manual_action` |
| 현행 API | order-orchestration-service: `GET /internal/sagas` (구현 후보)<br>order-orchestration-service: `GET /internal/stuck-sagas` (구현 후보) |
| 대표 이벤트 참조 | order-orchestration-service: `CheckoutSagaStateChanged`, `ReconciliationRequired`, `CompensationExecuted` |
| ES | 선택한 상품 관련 사건만 검색 ES로 전달 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 공통 outbox_event/inbox_event/request_record/dead_letter 및 Kafka/Connect 상태는 별도. Debezium은 outbox_event만 읽고 모든 업무 테이블을 ES로 복제하지 않음. 사가·실패 원인 검색 미연결. |
| **이번 ES 중심 처리 방향** | **사가·실패·전달 상태의 진단용 projection을 생성. 전체 이벤트 원문을 자동 공개하지 않음.** |

## A39. 설정·인프라·관측

담당 원천: 파일·플랫폼/운영 저장소

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | 파일·설정·외부 저장소; 부록 C 참조 |
| 현행 API | 전용 업무 API를 이 조사에 수록하지 않음; 운영·파일 인터페이스는 부록 C |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 로그 전용 ES: pmart-logs-YYYY.MM.dd |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 별도 |
| 현행 누락·단절 | 검색 ES와 로그 ES 분리. Config Server·Eureka·Prometheus/Grafana 등은 기존 운영 경로. rag-query에 로그/지표 조회 어댑터 없음. 비밀값은 제외하고 상태 메타데이터만 검토. |
| **이번 ES 중심 처리 방향** | **권한별 로그 ES·선별 관측/설정 상태 검색. 비밀값 제외. 검색 진입점의 운영 조회 경계를 별도 정의.** |

## A40. 통계·분석·예측 결과

담당 원천: order-service, case-service, delivery-execution-service, storefront-service, mfc-inbound-service

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | **storefront-service**: `sku_sales_line`, `product_ranking_signal`<br>**mfc-inbound-service**: `handover_sale_daily`<br>**delivery-execution-service**: `rider_earning` |
| 현행 API | order-service: `GET /orders/metrics/summary` (구현 후보)<br>case-service: `GET /cases/metrics` (구현 후보)<br>delivery-execution-service: `GET /delivery-stats` (구현 후보) |
| 대표 이벤트 참조 | storefront-service: `ProductRankingSignalsChanged` |
| ES | 상품 랭킹·search-log 집계 일부 |
| 임베딩 | 지표 자체 전용 없음 |
| 기존 새 RAG 연결 | 부분/미연결 |
| 현행 누락·단절 | 현재 집계 API는 존재. 통합 데이터웨어하우스/전체 지표 ES/신규 RAG 집계 실행기는 없음. 미래 예측은 #18의 구현 범위와 구분. |
| **이번 ES 중심 처리 방향** | **지표 정의·집계 단위·기간·시점을 ES 모델과 aggregation으로 구현. 온라인 통계 API 호출 제외.** |

## A41. 시뮬레이션·테스트 데이터

담당 원천: 파일·플랫폼/운영 저장소

| 구분 | 조사 내용 |
|---|---|
| 테이블/저장 | 파일·설정·외부 저장소; 부록 C 참조 |
| 현행 API | 전용 업무 API를 이 조사에 수록하지 않음; 운영·파일 인터페이스는 부록 C |
| 대표 이벤트 참조 | 발행/소비를 확인한 대표 사건 없음. 계약/동적 이름 등의 미확인은 부록 D 참고 |
| ES | 독립 통합 검색 경로 없음 |
| 임베딩 | 전용 없음 |
| 기존 새 RAG 연결 | 미연결 |
| 현행 누락·단절 | 시뮬레이터 로컬 파일·상태와 실제 업무 API로 만든 시험 행이 공존. 서비스 DB에 시험 데이터가 들어갈 수 있음. 신규 RAG는 실데이터/시뮬레이션 출처 필터·시나리오 검색이 없음. |
| **이번 ES 중심 처리 방향** | **시나리오/실험 결과 메타데이터와 업무 데이터 출처를 구분. 실제/시뮬레이션 필터 없이는 통합 집계 금지.** |


# 부록 B. 현재 검색·벡터 저장소

| 별칭/저장소 | 코드상 정의/역할 | 전달된 운영 관측 | 새 rag-query 사용 |
|---|---|---|---|
| products | products-v11, 상품 문서·semanticVector | 505문서, 벡터 505 | 아니오 |
| sku-prices | sku-prices-v1, 기본가 | 504문서 | 아니오 |
| sku-discounts | sku-discounts-v1, 표시 할인 | 331문서 | 아니오 |
| sku-handlings | sku-handlings-v1, 센터 취급 | 504문서 | 아니오 |
| search-recent | search-recent-v1, 개인 최근 검색 | 존재, 개별 건수 보완 | 아니오 |
| search-log | search-log-v1, 검색 기록/집계 | 존재, 개별 건수 보완 | 아니오 |
| search-terms | search-terms-v1, 오타 사전 | 존재 | 아니오 |
| search-synonym-rules | search-synonym-rules-v1, 동의어 규칙 | 존재 | 아니오 |
| rag-operator | 신규 생성 기본 v2, 운영자 문서 청크 | v2, 651청크 | 예 |
| rag-customer | 신규 생성 기본 v2, 고객 문서 청크 | v2, 197청크 | 예 |
| products-v10 | alias 없는 구 상품 인덱스 | 504문서 잔존 | 아니오 |
| mfc-lots | 요구 문서에만 존재 | 해당 업무 인덱스 없음 | 아니오 |
| pmart-logs-YYYY.MM.dd | 별도 로그 ES, Logstash logs.conf | 이번 원문에 일별 건수 없음 | 아니오 |
| embedding_service.chunk_vector/embedding_cache | 새 문서 pgvector, scope·chunkId·model_version | 문서 벡터 경로 확인, 실제 완전성 대조 필요 | embedding API로 사용 |
| 기존 Assistant별 doc_chunk/embedding_cache | 기존 문서 벡터 DB | 서비스 두 개 중지; DB 보존 상태 별도 확인 | 아니오 |

SearchIndex의 별칭/버전 정의와 실제 alias는 별도 확인한다. RagIndex는 기존 alias가 있으면 새로 만들지 않으므로 코드 기본 v2만 보고 운영 대상 버전을 추정하지 않는다.

# 부록 C. 핵심 근거·비SQL 원천·기존 정책

경로는 모두 `pmart-backend/` 저장소 내부 기준이다. 다른 컴퓨터에서 저장소를 열어 이 상대경로를 찾으면 된다. 본문에 결론과 필요한 코드 일부를 포함했으므로 아래 파일을 별도 첨부로 받을 필요는 없다.

| 경로 | 확인 내용 / 작업 연결 |
|---|---|
| deploy/local/connectors/outbox-connector.template.json | public.outbox_event만 캡처, topic 필드로 토픽 라우팅. 업무 테이블 전체 복제 아님 |
| services/search-service/src/main/logstash/search-index.conf | 5개 입력 토픽, 상품/가격/취급/랭킹/할인 투영, 콘텐츠 API 보강, DLT |
| services/search-service/src/main/java/com/pmart/search/infrastructure/SearchIndex.java | 8개 검색 별칭 및 버전 정의 |
| services/search-service/src/main/java/com/pmart/search/application/SemanticEnricher.java | 상품 임베딩 작업, 해시 skip, 조회 2,000건, 실패 시 다음 주기 |
| services/search-service/src/main/java/com/pmart/search/domain/SemanticRules.java | 상품 임베딩 입력, 설명 400자 제한 |
| services/search-service/src/main/java/com/pmart/search/infrastructure/ContentAvailabilityClient.java | 온라인 상품 검색의 콘텐츠/가용 API 의존. 통합 경로에서 그대로 사용하면 업무 조회 0 조건 위반 |
| services/search-service/src/main/java/com/pmart/search/infrastructure/CategoryTreeClient.java | 카테고리/필터 API 캐시; 콜드 시작 등 전이 호출 점검 |
| services/search-service/src/main/java/com/pmart/search/api/InternalController.java | index-status만 구현, reindex-requests 기본 501 |
| services/rag-query-service/src/main/java/com/pmart/ragquery/application/RagSearch.java | 두 rag alias, ES→신뢰도→벡터·RRF, 직원 HYBRID 생성 |
| services/rag-query-service/src/main/java/com/pmart/ragquery/domain/SearchConfidenceEvaluator.java | 원래 BM25 점수·Nori 토큰으로 coverage/relGap 평가 |
| services/rag-query-service/src/main/java/com/pmart/ragquery/api/RagSearchController.java | 직원/고객 토큰 범위. 업무별 ACL은 아직 없음 |
| services/integration-service/src/main/java/com/pmart/integration/application/DocsProperties.java | .md 포함, README.md 제외 |
| services/integration-service/src/main/java/com/pmart/integration/application/DocsWebhookFlow.java | Spring Integration HTTP webhook·추출·chunking 전달 |
| services/chunking-service/src/main/java/com/pmart/chunking/domain/AccessScope.java | operator/**, customer/customer_app/**, customer/faq/** 범위 |
| services/chunking-service/src/main/java/com/pmart/chunking/infrastructure/RagIndex.java | v2 기본 생성, 문서 반영/퇴역, alias 보존 |
| services/embedding-service/src/main/java/com/pmart/embedding/application/Reconciler.java | 문서 해시 비교 사각지대 |
| services/embedding-service/src/main/java/com/pmart/embedding/application/DocumentEmbedding.java | sync 진입 후 chunkId·모델 판 검사·캐시·갱신 |
| services/embedding-service/src/main/java/com/pmart/embedding/infrastructure/EsChunks.java | 문서 10,000개·청크 1,000개 상한, ACTIVE 범위 |
| services/embedding-service/src/main/java/com/pmart/embedding/infrastructure/VectorStore.java | pgvector 집계·최근접·모델 필터 검토 |
| services/customer-assistant-service/src/main/java/com/pmart/customerassistant/infrastructure/OrderClient.java | 기존 본인 주문 API 호출 코드. 이번 새 경로로 이전하지 않음 |
| services/customer-assistant-service/src/main/java/com/pmart/customerassistant/infrastructure/ProductSearchClient.java | 기존 상품 검색 API 호출 코드. 전이 업무 조회 확인 필요 |
| services/ai-assistant-service/src/main/java/com/pmart/assistant/infrastructure/ProductSearchClient.java | 기존 직원 상담 상품 검색 호출 |
| services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/LotStockPublisher.java | LOT 사건·재발행. 예약만의 변화는 발행하지 않는 현행 범위 |
| contracts/events/MfcLotStockChanged.v1.json | LOT payload·version·보존·재발행 계약 |
| docs/architecture/service-requests/search-service.md | mfc-lots 검색 요구 SR-MFC-1 |
| services/audit-service/src/main/java/com/pmart/audit/api/AuditEntriesController.java | 일반 감사 조회 빈 구현 |
| services/audit-service/src/main/java/com/pmart/audit/api/InternalController.java | PII 감사 구현, 일반 감사 기록 default 501 |
| services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/application/RecallService.java | 리콜 구현·RecallIssued 발행 |

비SQL·공통 원천:

- 파일: 상품/리뷰/문의/배송/품질 사진은 각 서비스 DB의 메타데이터와 객체 저장소에 나뉜다. 상품의 imageUrl 색인은 이미지 내용의 임베딩이 아니다. OCR/PDF 추출은 현재 새 문서 파이프라인에 없다.
- 공통 DB 표: `outbox_event`, `inbox_event`, `request_record`, `dead_letter`. 정의는 `libraries/common-messaging/src/main/resources/db/migration/common/` 아래 V0_0_1/V0_0_2/V0_0_3에 있다. 각 서비스에 실제 적용됐는지는 해당 배포로 확인한다.
- Kafka/Connect: 토픽·파티션·offset·task·DLT는 전용 운영 상태이며 사용자 업무 문서와 다르다. 필요한 진단 메타데이터를 제한된 운영 검색으로 제공한다.
- 로그: `deploy/lan/elastic/logstash/logs.conf`는 별도 ES `pmart-logs-%{+YYYY.MM.dd}`로 쓴다. 검색 ES와 동일 저장소라고 가정하지 않는다.
- 관측: `deploy/lan/monitoring/`의 Grafana 데이터소스·대시보드·경보 설정, Config Server/Eureka/Actuator. 상태와 비밀 설정 원문은 구분한다.
- 시뮬레이터: 형제 저장소 pmart-mfc-simulation, pmart-rider-simulation과 backend docs/simulator/cdc·mfc·rider, seed/check 자료. 가상 시나리오와 업무 API를 통해 만들어진 테스트 행이 공존할 수 있다.

기존 통합 검토에서 가져온 정책 요약(현행 결정·설정과 대조):

- ADR-0051: 고객/운영자 서비스·문서 접근 격리와 모델 부하 분리의 근거가 있다. 이름 통합만으로 이를 없애지 않는다.
- ADR-0097: 새 RAG는 새 서비스로 구성하고 옛 Assistant 두 개는 제외했다. 서비스 병합이 필요하면 변경 결정이 필요하다.
- 과거 고객 정책: 회원만, 고객별 호출 제한(분당 5·일 50, 서울 자정), 질문 원문 대신 해시, 근거 없음이면 고객센터 안내, 주문 선택과 상태를 정해진 문장으로 표현. 이는 기존 검토에 기록된 값이며 최신 설정·사용자 지시와 대조한다.
- 옛 서비스의 ApprovalDecided/RAG_DOCUMENT 구독, 문서 수정·재색인 작업은 별도 이전 대상이다. 중지 상태에서 승인 건이 반영 대기로 남는지 확인한다.
- 현재 직원 답 생성의 정확성과 고객 답 생성 정책은 별도 평가가 필요하다. 같은 Ollama를 공유하므로 서비스 내부 스레드 풀만 나눠서는 모델 대기열이 격리되지 않는다.

# 부록 D. 서비스별 전체 조사 목록

다음은 수집한 서비스별 테이블 정의 453개와 API operation 1,116개 및 이벤트 코드 참조 목록이다. 부록 A의 카테고리별 대표 항목을 보완한다. **API 목록은 원천 기능의 현황일 뿐 온라인 통합 조회 호출 지시가 아니다.**

표기:

- `I`: 계약 operationId override 또는 직접 Mapping을 정적으로 찾음. 실행 성공·모든 분기 구현을 보장하지 않음.
- `C`: 계약은 있으나 이 추출에서 구현 일치를 찾지 못함. 바로 미구현으로 단정하지 말고 해당 코드를 확인.
- `X`: 해당 서비스 모듈이 없음. 계약만 있음.
- `501`: 빈/default API임을 별도 확인.
- `SI`: Spring Integration의 비컨트롤러 HTTP 구현.
- `C1` 등은 각 서비스의 컨트롤러/구현 파일 약칭이다. 줄 번호는 조사 커밋 기준으로 변경될 수 있다.
- 테이블은 서비스별 DB 이름이다. 같은 이름의 표를 다른 서비스와 직접 JOIN하지 않는다. 생성 DDL의 잔존과 실제 사용 여부를 구분한다.
- 이벤트는 계약명과 같은 문자열의 main Java 참조다. 상수·주석·소비 코드도 포함하므로 실제 producer/consumer/토픽 연결을 운영 근거로 보완한다. 동적 이름·다른 언어 구현은 이 목록 밖일 수 있다.



## D. ai-assistant-service

카테고리: 34, 37; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/ai-assistant-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `index_snapshot` | `V1__init.sql:8` |
| `index_source_file` | `V1__init.sql:28` |
| `doc_chunk` | `V1__init.sql:37` |
| `embedding_cache` | `V1__init.sql:64` |
| `policy_answer` | `V1__init.sql:77` |
| `chat_session` | `V2__chat_session.sql:3` |
| `knowledge_document` | `V3__knowledge_documents.sql:6` |
| `knowledge_document_version` | `V3__knowledge_documents.sql:23` |
| `knowledge_draft` | `V3__knowledge_documents.sql:39` |
| `knowledge_application` | `V3__knowledge_documents.sql:60` |
| `knowledge_reindex` | `V3__knowledge_documents.sql:73` |

### API 계약과 구현 후보

계약: `contracts/openapi/ai-assistant-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/ai-assistant-service/src/main/java/com/pmart/assistant/api/AssistantController.java`
- `C2`: `services/ai-assistant-service/src/main/java/com/pmart/assistant/api/ConsultController.java`
- `C3`: `services/ai-assistant-service/src/main/java/com/pmart/assistant/api/KnowledgeController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `GET /actuator/health` | `getAssistantHealth` |
| I | `POST /assistant/policy-questions` | `askPolicyQuestion / C1:42` |
| I | `GET /assistant/policy-questions` | `findPolicyAnswerByRequestId / C1:115` |
| I | `GET /assistant/question-history` | `listMyPolicyQuestions / C1:128` |
| I | `GET /assistant/policy-questions/{answerId}` | `getPolicyAnswer / C1:122` |
| I | `GET /assistant/chat-sessions` | `listMyChatSessions / C1:59` |
| I | `GET /assistant/chat-sessions/{sessionId}` | `getMyChatSession / C1:83` |
| I | `DELETE /assistant/chat-sessions/{sessionId}` | `deleteMyChatSession / C1:95` |
| I | `GET /assistant/knowledge-documents` | `listKnowledgeDocuments / C3:43` |
| I | `GET /assistant/knowledge-documents/detail` | `getKnowledgeDocument / C3:54` |
| I | `GET /assistant/knowledge-applications` | `listKnowledgeApplications / C3:66` |
| I | `GET /assistant/knowledge-drafts` | `listMyKnowledgeDrafts / C3:77` |
| I | `POST /assistant/knowledge-drafts` | `createKnowledgeDraft / C3:87` |
| I | `GET /assistant/knowledge-drafts/{draftId}` | `getKnowledgeDraft / C3:102` |
| I | `PUT /assistant/knowledge-drafts/{draftId}` | `updateKnowledgeDraft / C3:107` |
| I | `DELETE /assistant/knowledge-drafts/{draftId}` | `discardKnowledgeDraft / C3:114` |
| I | `GET /assistant/consult-guides` | `getConsultGuide / C2:22` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/ai-assistant-service/src/main/java/com/pmart/assistant/infrastructure/ApprovalMessaging.java:61`
- `ApprovalDecided`: `services/ai-assistant-service/src/main/java/com/pmart/assistant/application/KnowledgeApprovals.java:60`

## D. api-gateway

카테고리: 플랫폼/조회 보조; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/api-gateway.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `GET /actuator/health` | `getGatewayHealth` |
| C | `GET /gateway/routes` | `listGatewayRoutes` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. approval-service

카테고리: 30; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/approval-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `change_request` | `V2__approval_minimal.sql:4` |
| `approval` | `V2__approval_minimal.sql:19` |
| `approval_decision` | `V2__approval_minimal.sql:42` |
| `application_receipt` | `V3__application_receipt.sql:4` |
| `approval_ref_use` | `V5__approval_ref_use.sql:5` |

### API 계약과 구현 후보

계약: `contracts/openapi/approval-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/approval-service/src/main/java/com/pmart/approval/api/ApprovalsController.java`
- `C2`: `services/approval-service/src/main/java/com/pmart/approval/api/ChangeRequestsController.java`
- `C3`: `services/approval-service/src/main/java/com/pmart/approval/api/InternalController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /change-requests` | `createChangeRequest / C2:30` |
| I | `GET /change-requests/{changeRequestId}` | `getChangeRequest / C2:42` |
| I | `POST /change-requests/{changeRequestId}/submissions` | `submitChangeRequest / C2:48` |
| C | `POST /change-requests/{changeRequestId}/withdrawals` | `withdrawChangeRequest` |
| I | `GET /approvals` | `listApprovals / C1:44` |
| I | `GET /approvals/{approvalId}` | `getApproval / C1:82` |
| I | `POST /approvals/{approvalId}/decisions` | `decideApproval / C1:105` |
| I | `GET /approvals/{approvalId}/decisions/{decisionId}` | `getDecision / C1:127` |
| C | `POST /approvals/{approvalId}/re-reviews` | `requestReReview` |
| I | `GET /approvals/{approvalId}/receipts` | `listApplicationReceipts / C1:94` |
| C | `POST /internal/application-receipts` | `reportApplicationReceipt` |
| I | `POST /internal/approval-ref-checks` | `checkApprovalRef / C3:27` |
| I | `POST /internal/approval-ref-uses` | `useApprovalRef / C3:34` |
| C | `POST /batch-changes` | `createBatchChange` |
| C | `GET /batch-changes/{batchId}` | `getBatchChange` |
| C | `GET /batch-changes/{batchId}/rows` | `listBatchChangeRows` |
| C | `GET /policy-references` | `listPolicyReferences` |
| C | `POST /policy-references` | `registerPolicyReference` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/approval-service/src/main/java/com/pmart/approval/application/ApplicationReceiptRecorder.java:30`
- `ApprovalDecided`: `services/approval-service/src/main/java/com/pmart/approval/application/ApprovalService.java:324` (참조 2곳)
- `ChangeRequestSubmitted`: `services/approval-service/src/main/java/com/pmart/approval/application/ApprovalService.java:238`
- `GrantRequested`: `services/approval-service/src/main/java/com/pmart/approval/infrastructure/EventConsumersConfig.java:30`

## D. audit-service

카테고리: 33; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/audit-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `pii_access_log` | `V2__pii_access_log.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/audit-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/audit-service/src/main/java/com/pmart/audit/api/InternalController.java`
- `C2`: `services/audit-service/src/main/java/com/pmart/audit/api/PiiAccessLogsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| 501 | `POST /internal/audit-entries` | `recordAuditEntry` |
| 501 | `GET /audit-entries` | `listAuditEntries` |
| 501 | `GET /audit-entries/{auditEntryId}` | `getAuditEntry` |
| I | `GET /pii-access-logs` | `listPiiAccessLogs / C2:28` |
| I | `GET /pii-access-logs/{piiAccessLogId}` | `getPiiAccessLogForStaff / C2:60` |
| I | `POST /internal/pii-access-logs` | `recordPiiAccessLog / C1:32` |
| I | `GET /internal/pii-access-logs/{piiAccessLogId}` | `getPiiAccessLog / C1:67` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. auth-service

카테고리: 29; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/auth-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `operator_account` | `V2__operator_accounts_sessions.sql:4` |
| `auth_session` | `V2__operator_accounts_sessions.sql:26` |
| `refresh_token` | `V2__operator_accounts_sessions.sql:44` |
| `customer_account` | `V3__customer_social_login.sql:5` |
| `social_identity` | `V3__customer_social_login.sql:15` |
| `social_auth_request` | `V3__customer_social_login.sql:27` |
| `social_auth_restriction` | `V3__customer_social_login.sql:46` |
| `staff_admin_event_seen` | `V4__staff_admin_event_seen.sql:3` |
| `withdrawn_social_identifier` | `V6__withdrawn_social_identifier.sql:8` |
| `naver_profile_email` | `V7__naver_profile_email.sql:7` |

### API 계약과 구현 후보

계약: `contracts/openapi/auth-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/auth-service/src/main/java/com/pmart/auth/api/DevCustomerTokenController.java`
- `C2`: `services/auth-service/src/main/java/com/pmart/auth/api/InternalController.java`
- `C3`: `services/auth-service/src/main/java/com/pmart/auth/api/KeysController.java`
- `C4`: `services/auth-service/src/main/java/com/pmart/auth/api/LoginsController.java`
- `C5`: `services/auth-service/src/main/java/com/pmart/auth/api/OAuthCallbacksController.java`
- `C6`: `services/auth-service/src/main/java/com/pmart/auth/api/TokensController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/dev-customer-tokens` | `issueDevCustomerToken / C1:30` |
| I | `POST /auth/guest-sessions` | `startGuestSession / C4:74` |
| I | `POST /auth/naver-token-exchanges` | `exchangeNaverCode / C4:39` |
| I | `POST /auth/social-logins` | `socialLogin / C4:60` |
| I | `GET /auth/social-logins/{authRequestId}` | `getSocialLogin / C4:86` |
| I | `POST /auth/social-logins/{authRequestId}/identity-verifications` | `startSocialLoginIdentityVerification / C4:121` |
| I | `POST /auth/social-logins/{authRequestId}/identity-verifications/{verificationId}/confirmations` | `confirmSocialLoginIdentityVerification / C4:144` |
| I | `POST /auth/social-logins/{authRequestId}/completions` | `completeSocialLogin / C4:91` |
| I | `GET /auth/oauth-callbacks/naver/customer` | `naverCallbackCustomer / C5:23` |
| I | `GET /auth/oauth-callbacks/naver/rider` | `naverCallbackRider / C5:29` |
| I | `POST /auth/tokens` | `refreshTokens / C6:29` |
| I | `POST /auth/logouts` | `logout / C6:37` |
| I | `GET /auth/sessions/current` | `getCurrentSession / C6:44` |
| I | `GET /internal/customers/activities` | `getCustomerActivities / C2:42` |
| I | `POST /internal/customers/{accountId}/reauthentications` | `verifyCustomerReauthentication / C2:30` |
| I | `GET /internal/jwks` | `getJwks / C3:27` |
| C | `POST /internal/authorizations` | `authorize` |
| C | `GET /internal/authorizations/{decisionId}` | `getAuthorizationDecision` |
| C | `POST /internal/grant-applications` | `applyGrant` |
| C | `GET /internal/grant-applications/{requestId}` | `getGrantApplication` |
| C | `GET /internal/principals/{principalId}/grants` | `listGrants` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CustomerAuthenticated`: `services/auth-service/src/main/java/com/pmart/auth/application/CustomerSocialLoginService.java:854`
- `CustomerRestricted`: `services/auth-service/src/main/java/com/pmart/auth/application/CustomerSuspensions.java:30`
- `CustomerWithdrawalCompleted`: `services/auth-service/src/main/java/com/pmart/auth/application/CustomerWithdrawalService.java:39`
- `SubjectBlocked`: `services/auth-service/src/main/java/com/pmart/auth/application/SessionBlocks.java:47`

## D. backoffice-bff

카테고리: 플랫폼/조회 보조; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/backoffice-bff.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/backoffice-bff/src/main/java/com/pmart/backoffice/bff/api/CommandsController.java`
- `C2`: `services/backoffice-bff/src/main/java/com/pmart/backoffice/bff/api/ViewsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /views/unified-lookup` | `getUnifiedLookupView / C2:117` |
| I | `GET /views/approval-inbox` | `getApprovalInboxView / C2:182` |
| I | `GET /views/pending-work` | `getPendingWorkView / C2:175` |
| I | `GET /views/claims` | `getClaimsView / C2:236` |
| I | `GET /views/customer-search` | `getCustomerSearchView / C2:196` |
| I | `GET /views/customer/{customerId}` | `getCustomerView / C2:205` |
| I | `GET /views/customers` | `getCustomerListView / C2:211` |
| I | `GET /views/customer-metrics` | `getCustomerMetricsView / C2:228` |
| I | `GET /views/rider-complaints` | `getRiderComplaintsView / C2:253` |
| I | `GET /views/case-inbox` | `getCaseInboxView / C2:88` |
| C | `GET /views/replenishment-status` | `getReplenishmentStatusView` |
| C | `GET /views/trip-control` | `getTripControlView` |
| I | `GET /views/live-delivery` | `getLiveDeliveryView / C2:124` |
| I | `GET /views/packing-handover` | `getPackingHandoverView / C2:133` |
| I | `GET /views/work-counts` | `getWorkCountsView / C2:169` |
| I | `GET /views/metrics` | `getMetricsView / C2:142` |
| I | `GET /views/metrics/shortage-by-sku` | `getShortageBySkuView / C2:155` |
| I | `POST /commands/{targetService}/{command}` | `proxyCommand / C1:29` |
| I | `GET /commands/{targetService}/{command}/{requestId}` | `getProxiedCommandResult / C1:45` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. cart-service

카테고리: 6; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cart-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `cart` | `V2__carts.sql:5` |
| `cart_item` | `V2__carts.sql:21` |
| `cart_change` | `V2__carts.sql:37` |
| `cart_merge` | `V2__carts.sql:46` |

### API 계약과 구현 후보

계약: `contracts/openapi/cart-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cart-service/src/main/java/com/pmart/cart/api/CartsController.java`
- `C2`: `services/cart-service/src/main/java/com/pmart/cart/api/InternalController.java`
- `C3`: `services/cart-service/src/main/java/com/pmart/cart/api/ItemsController.java`
- `C4`: `services/cart-service/src/main/java/com/pmart/cart/api/MergesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /carts` | `createOrGetCart / C1:28` |
| I | `GET /carts/{cartId}` | `getCart / C1:44` |
| I | `POST /carts/{cartId}/items` | `addCartItem / C3:35` |
| I | `PATCH /carts/{cartId}/items/{itemId}` | `changeCartItem / C3:57` |
| I | `DELETE /carts/{cartId}/items/{itemId}` | `deleteCartItem / C3:80` |
| I | `GET /carts/{cartId}/change-requests/{requestId}` | `getCartChangeRequest / C3:99` |
| I | `POST /carts/{cartId}/merges` | `mergeCart / C4:24` |
| I | `GET /carts/{cartId}/merges/{mergeId}` | `getCartMerge / C4:51` |
| I | `GET /internal/carts/{cartId}/selected-items` | `getSelectedItemsInternal / C2:27` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CartItemChangeApplied`: `services/cart-service/src/main/java/com/pmart/cart/application/CartService.java:503`
- `CustomerWithdrawalCompleted`: `services/cart-service/src/main/java/com/pmart/cart/infrastructure/CustomerEventConsumers.java:20`
- `OrderConfirmed`: `services/cart-service/src/main/java/com/pmart/cart/infrastructure/OrderEventConsumers.java:23`

## D. case-service

카테고리: 31, 36, 40; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/case-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `cs_intake` | `V10__cs_intake.sql:4` |
| `inquiry_photo` | `V12__inquiry_photo.sql:3` |
| `inquiry_satisfaction` | `V13__inquiry_satisfaction.sql:4` |
| `case_action_request` | `V15__action_request.sql:4` |
| `inquiry_closure` | `V16__inquiry_closure.sql:4` |
| `case_view` | `V17__case_view.sql:3` |
| `display_number_counter` | `V20__display_numbers.sql:5` |
| `customer_note` | `V22__customer_note.sql:3` |
| `customer_restriction_copy` | `V23__customer_restriction_copy.sql:2` |
| `case_delivery_copy` | `V24__misdelivery_inquiry.sql:6` |
| `inquiry_misdelivery` | `V24__misdelivery_inquiry.sql:20` |
| `case_record` | `V2__inquiry.sql:4` |
| `cs_inquiry` | `V2__inquiry.sql:13` |
| `cs_inquiry_reply` | `V2__inquiry.sql:32` |
| `rider_complaint` | `V3__rider_complaint.sql:5` |
| `case_history` | `V4__case_inbox.sql:29` |
| `dispatch_failure_watch` | `V5__dispatch_failure_watch.sql:3` |
| `case_obligation` | `V7__obligation.sql:3` |
| `case_obligation_resolution` | `V7__obligation.sql:25` |
| `shift_handover` | `V8__shift_handover.sql:3` |
| `shift_handover_item` | `V8__shift_handover.sql:23` |
| `case_note` | `V9__case_note.sql:3` |

### API 계약과 구현 후보

계약: `contracts/openapi/case-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/case-service/src/main/java/com/pmart/cases/api/ActionRequestsController.java`
- `C2`: `services/case-service/src/main/java/com/pmart/cases/api/CasesController.java`
- `C3`: `services/case-service/src/main/java/com/pmart/cases/api/CustomerNotesController.java`
- `C4`: `services/case-service/src/main/java/com/pmart/cases/api/InquiriesController.java`
- `C5`: `services/case-service/src/main/java/com/pmart/cases/api/InquiryPhotosController.java`
- `C6`: `services/case-service/src/main/java/com/pmart/cases/api/IntakesController.java`
- `C7`: `services/case-service/src/main/java/com/pmart/cases/api/ObligationsController.java`
- `C8`: `services/case-service/src/main/java/com/pmart/cases/api/RiderComplaintsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /cases` | `createCase / C2:259` |
| I | `GET /cases` | `listCases / C2:198` |
| I | `GET /cases/metrics` | `getCaseMetrics / C2:114` |
| I | `GET /cases/metrics/sla` | `getCaseSlaMetrics / C2:87` |
| I | `GET /cases/{caseId}` | `getCase / C2:252` |
| I | `POST /cases/{caseId}/assignments` | `assignCase / C2:297` |
| I | `POST /cases/{caseId}/transfers` | `transferCase / C2:345` |
| I | `POST /cases/{caseId}/closures` | `closeCase / C2:314` |
| I | `POST /cases/{caseId}/reopenings` | `reopenCase / C2:332` |
| I | `POST /cases/{caseId}/views` | `markCaseSeen / C2:246` |
| I | `POST /cases/{caseId}/notes` | `createCaseNote / C2:158` |
| I | `GET /cases/{caseId}/notes` | `listCaseNotes / C2:167` |
| I | `POST /cases/{caseId}/notes/{noteId}/maskings` | `maskCaseNote / C2:174` |
| I | `POST /cases/{caseId}/obligations` | `createObligation / C7:36` |
| I | `GET /obligations` | `listObligations / C7:66` |
| I | `GET /obligations/{obligationId}` | `getObligation / C7:61` |
| I | `POST /obligations/{obligationId}/resolutions` | `resolveObligation / C7:82` |
| I | `POST /cases/{caseId}/action-requests` | `createActionRequest / C1:27` |
| I | `GET /cases/{caseId}/action-requests/{actionRequestId}` | `getActionRequest / C1:53` |
| I | `POST /cases/{caseId}/action-requests/{actionRequestId}/results` | `recordActionRequestResult / C1:58` |
| I | `POST /cs-intakes` | `createCsIntake / C6:108` |
| I | `GET /cs-intakes` | `listCsIntakes / C6:142` |
| I | `GET /cs-intakes/{intakeId}` | `getCsIntake / C6:137` |
| I | `POST /inquiries` | `createInquiry / C4:140` |
| I | `GET /inquiries` | `listInquiries / C4:159` |
| I | `GET /inquiries/{inquiryId}` | `getInquiry / C4:208` |
| I | `POST /inquiries/{inquiryId}/photos` | `addInquiryPhotos / C4:133` |
| I | `POST /inquiry-photos` | `uploadInquiryPhoto / C5:32` |
| I | `GET /inquiry-photos/{photoId}` | `getInquiryPhoto / C5:45` |
| I | `GET /inquiries/satisfaction-summary` | `getInquirySatisfactionSummary / C4:235` |
| I | `GET /inquiries/satisfaction-summary/by-agent` | `getInquirySatisfactionByAgent / C4:251` |
| I | `GET /inquiries/satisfaction-ratings` | `listInquirySatisfactionRatings / C4:276` |
| I | `POST /inquiries/{inquiryId}/misdelivery-choices` | `chooseInquiryMisdelivery / C4:327` |
| I | `POST /inquiries/{inquiryId}/satisfaction` | `rateInquiry / C4:226` |
| I | `POST /inquiries/{inquiryId}/closures` | `closeInquiry / C4:119` |
| I | `GET /inquiries/{inquiryId}/messages` | `listInquiryMessages / C4:70` |
| I | `POST /inquiries/{inquiryId}/messages` | `postInquiryMessage / C4:83` |
| I | `POST /inquiries/{inquiryId}/replies` | `replyInquiry / C4:213` |
| C | `POST /help-requests` | `createHelpRequest` |
| C | `GET /help-requests/{intakeId}` | `getHelpRequest` |
| I | `POST /shift-handovers` | `createShiftHandover / C6:48` |
| I | `GET /shift-handovers` | `listShiftHandovers / C6:97` |
| I | `GET /shift-handovers/{shiftHandoverId}` | `getShiftHandover / C6:92` |
| I | `POST /shift-handovers/{shiftHandoverId}/acceptances` | `acceptShiftHandover / C6:73` |
| I | `POST /shift-handovers/{shiftHandoverId}/cancellations` | `cancelShiftHandover / C6:85` |
| I | `POST /customer-notes` | `createCustomerNote / C3:30` |
| I | `GET /customer-notes` | `listCustomerNotes / C3:37` |
| I | `POST /customer-notes/{noteId}/revisions` | `reviseCustomerNote / C3:50` |
| I | `POST /customer-notes/{noteId}/deletions` | `deleteCustomerNote / C3:57` |
| I | `POST /rider-complaints` | `recordRiderComplaint / C8:33` |
| I | `GET /rider-complaints` | `listRiderComplaints / C8:49` |
| I | `GET /rider-complaints/counts` | `countRiderComplaints / C8:79` |
| I | `GET /rider-complaints/{complaintId}` | `getRiderComplaint / C8:111` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CaseAssigned`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:863` (참조 2곳)
- `CaseClosed`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:925`
- `CaseOpened`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:1234`
- `CaseReopened`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:985`
- `CaseTransferred`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:1065`
- `ClaimClosed`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:102` (참조 2곳)
- `CompensationExecuted`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:487` (참조 3곳)
- `CustomerProfanityDetected`: `services/case-service/src/main/java/com/pmart/cases/application/ProfanityGuard.java:76`
- `CustomerRestricted`: `services/case-service/src/main/java/com/pmart/cases/application/CustomerRestrictions.java:26`
- `DeliveryCompleted`: `services/case-service/src/main/java/com/pmart/cases/application/MisdeliveryInquiryService.java:103` (참조 4곳)
- `DeliveryCreated`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:636` (참조 6곳)
- `DeliveryIncidentRaised`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:121`
- `DispatchDelayed`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:52` (참조 2곳)
- `DispatchFailed`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:54` (참조 2곳)
- `HelpRequestReopened`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:50` (참조 2곳)
- `InquiryAnswered`: `services/case-service/src/main/java/com/pmart/cases/application/InquiryService.java:427`
- `MisdeliveryConfirmed`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:777` (참조 2곳)
- `ObligationCreated`: `services/case-service/src/main/java/com/pmart/cases/application/ObligationService.java:173`
- `ObligationResolved`: `services/case-service/src/main/java/com/pmart/cases/application/ObligationService.java:305`
- `PaymentMismatch`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:486` (참조 3곳)
- `PaymentResultUnknown`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:350` (참조 4곳)
- `QualityIncidentImpactAssessed`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:116`
- `ReconciliationRequired`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:485` (참조 3곳)
- `ReturnDelivered`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:128` (참조 2곳)
- `ReturnPickedUp`: `services/case-service/src/main/java/com/pmart/cases/application/CaseInboxService.java:673` (참조 3곳)
- `ReturnRecoveryFailed`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:102`
- `RiderComplaintRecorded`: `services/case-service/src/main/java/com/pmart/cases/application/RiderComplaintService.java:38`
- `RiderInquiryAnswered`: `services/case-service/src/main/java/com/pmart/cases/application/InquiryService.java:407`
- `RiderLocationStale`: `services/case-service/src/main/java/com/pmart/cases/infrastructure/CaseEventConsumers.java:78`
- `RiderProfanityDetected`: `services/case-service/src/main/java/com/pmart/cases/application/ProfanityGuard.java:76`
- `ShiftHandoverCompleted`: `services/case-service/src/main/java/com/pmart/cases/application/ShiftHandoverService.java:264`

## D. cdc-inbound-service

카테고리: 14; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cdc-inbound-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `putaway_task` | `V2__putaway_task.sql:3` |
| `work_result` | `V2__putaway_task.sql:33` |
| `replenishment_check` | `V2__putaway_task.sql:51` |

### API 계약과 구현 후보

계약: `contracts/openapi/cdc-inbound-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cdc-inbound-service/src/main/java/com/pmart/cdc/inbound/api/InternalController.java`
- `C2`: `services/cdc-inbound-service/src/main/java/com/pmart/cdc/inbound/api/PutawayTasksController.java`
- `C3`: `services/cdc-inbound-service/src/main/java/com/pmart/cdc/inbound/api/ReplenishmentMovesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /cdcs/{cdcId}/putaway-tasks` | `createPutawayTask / C2:32` |
| I | `GET /cdcs/{cdcId}/putaway-tasks` | `listPutawayTasks / C2:52` |
| I | `GET /cdcs/{cdcId}/putaway-tasks/{taskId}` | `getPutawayTask / C2:73` |
| I | `POST /cdcs/{cdcId}/putaway-tasks/{taskId}/cancellations` | `cancelPutawayTask / C2:78` |
| I | `GET /cdcs/{cdcId}/replenishment-checks` | `listReplenishmentChecks / C3:22` |
| I | `POST /internal/putaway-task-claims` | `claimPutawayTask / C1:24` |
| I | `POST /internal/work-results` | `receiveWorkResult / C1:41` |
| C | `POST /asn` | `createAsn` |
| C | `GET /asn/{asnId}` | `getAsn` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. cdc-inventory-service

카테고리: 13; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cdc-inventory-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `sku_projection` | `V2__sku_projection_and_handling.sql:8` |
| `center_sku_handling` | `V2__sku_projection_and_handling.sql:31` |
| `center_sku_handling_history` | `V2__sku_projection_and_handling.sql:43` |
| `stock_lot` | `V3__stock_ledger.sql:6` |
| `stock_balance` | `V3__stock_ledger.sql:19` |
| `safety_stock` | `V3__stock_ledger.sql:36` |
| `allocation` | `V3__stock_ledger.sql:48` |
| `allocation_line` | `V3__stock_ledger.sql:62` |
| `allocation_lot` | `V3__stock_ledger.sql:71` |
| `transit` | `V3__stock_ledger.sql:87` |
| `transit_line` | `V3__stock_ledger.sql:105` |
| `inventory_commit` | `V3__stock_ledger.sql:123` |
| `inventory_commit_delta` | `V3__stock_ledger.sql:135` |
| `recount_hold` | `V5__recount_hold.sql:3` |
| `count_session` | `V6__count_session.sql:3` |
| `count_location` | `V6__count_session.sql:23` |
| `count_line` | `V6__count_session.sql:33` |
| `transit_receipt` | `V7__transit_receipt.sql:10` |
| `transit_receipt_line` | `V8__receipt_correction.sql:3` |
| `transit_receipt_correction` | `V8__receipt_correction.sql:15` |
| `transit_closure` | `V9__transit_loss.sql:3` |
| `transit_loss` | `V9__transit_loss.sql:16` |

### API 계약과 구현 후보

계약: `contracts/openapi/cdc-inventory-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/AllocationsController.java`
- `C2`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/AvailabilityController.java`
- `C3`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/CommitsController.java`
- `C4`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/CountsController.java`
- `C5`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/PostingsController.java`
- `C6`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/ReconciliationController.java`
- `C7`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/SkuHandlingsController.java`
- `C8`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/api/SkusController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /internal/availability` | `getAvailability / C2:83` |
| I | `POST /internal/allocations` | `createAllocation / C1:39` |
| I | `GET /internal/allocations/{allocationId}` | `getAllocation / C1:74` |
| I | `POST /internal/allocations/{allocationId}/releases` | `releaseAllocation / C1:89` |
| I | `POST /internal/allocations/{allocationId}/additions` | `addToAllocation / C1:113` |
| I | `POST /internal/departure-postings` | `postDeparture / C5:281` |
| I | `POST /internal/receipt-acks` | `acknowledgeReceipt / C5:144` |
| I | `POST /internal/move-postings` | `postMove / C5:207` |
| I | `POST /internal/quality-postings` | `postQualityChange / C5:56` |
| C | `POST /internal/loss-postings` | `postTransportLoss` |
| I | `POST /internal/transit-closures` | `recordTransitClosure / C5:82` |
| I | `POST /cdcs/{cdcId}/transit-losses` | `postTransitLoss / C5:104` |
| C | `POST /internal/adjustments` | `postAdjustment` |
| I | `POST /internal/initial-balances` | `postInitialBalance / C5:236` |
| I | `POST /internal/safety-stocks` | `setSafetyStocks / C5:265` |
| I | `GET /internal/commits/{commitId}` | `getCommit / C3:27` |
| I | `GET /internal/transits` | `listTransits / C6:150` |
| I | `GET /internal/snapshots` | `getSnapshot / C2:88` |
| I | `GET /internal/lot-traces` | `getLotTrace / C6:33` |
| I | `GET /internal/daily-reconciliations` | `getDailyReconciliation / C6:74` |
| I | `GET /cdcs/{cdcId}/location-stocks` | `listCenterLocationStocks / C2:124` |
| I | `GET /cdcs/{cdcId}/transits` | `listCenterTransits / C6:175` |
| I | `GET /cdcs/{cdcId}/stock-movements` | `listStockMovements / C3:56` |
| I | `GET /cdcs/{cdcId}/stock-snapshot` | `getCenterStockSnapshot / C2:104` |
| I | `GET /cdcs/{cdcId}/recount-holds` | `listRecountHolds / C2:42` |
| I | `POST /cdcs/{cdcId}/recount-holds/{holdId}/releases` | `releaseRecountHold / C2:53` |
| I | `GET /cdcs/{cdcId}/count-sessions` | `listCountSessions / C4:44` |
| I | `POST /cdcs/{cdcId}/count-sessions` | `startCountSession / C4:33` |
| I | `GET /cdcs/{cdcId}/count-sessions/{sessionId}` | `getCountSession / C4:61` |
| I | `POST /cdcs/{cdcId}/count-sessions/{sessionId}/counts` | `submitFirstCount / C4:66` |
| I | `POST /cdcs/{cdcId}/count-sessions/{sessionId}/recounts` | `submitRecount / C4:81` |
| I | `POST /cdcs/{cdcId}/count-sessions/{sessionId}/decisions` | `decideCountSession / C4:96` |
| I | `GET /cdcs/{cdcId}/sku-handlings` | `listSkuHandlings / C7:37` |
| I | `POST /cdcs/{cdcId}/sku-handlings` | `changeSkuHandling / C7:54` |
| I | `POST /cdcs/{cdcId}/sku-handling-batches` | `changeSkuHandlingBatch / C7:83` |
| I | `GET /internal/skus/{sku}` | `getSkuProjection / C8:21` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `AllocationResult`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/AllocationService.java:634`
- `AllocationShortfall`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/CountService.java:457` (참조 2곳)
- `InventoryAdjustmentPosted`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/CountService.java:603` (참조 2곳)
- `LotBlocked`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/QualityService.java:307`
- `LotReleased`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/QualityService.java:312`
- `MfcReceiptPosted`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/infrastructure/MfcEventConsumers.java:21`
- `ProductVersionPublished`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/SkuProjector.java:45`
- `ReceiptCorrectionPosted`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/infrastructure/MfcEventConsumers.java:22` (참조 2곳)
- `SkuIssued`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/SkuProjector.java:44`
- `TransferDeparted`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/DepartureService.java:291`
- `TransitReconciled`: `services/cdc-inventory-service/src/main/java/com/pmart/cdc/inventory/application/ReceiptService.java:638`

## D. cdc-location-service

카테고리: 12; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cdc-location-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `location` | `V2__location_master.sql:4` |
| `location_state_history` | `V2__location_master.sql:33` |
| `aisle_pick_method` | `V3__aisle_pick_method.sql:3` |
| `space_reservation` | `V4__space_reservation.sql:3` |
| `space_reservation_line` | `V4__space_reservation.sql:17` |
| `dock_reservation` | `V5__dock_reservation.sql:2` |

### API 계약과 구현 후보

계약: `contracts/openapi/cdc-location-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cdc-location-service/src/main/java/com/pmart/cdc/location/api/DocksController.java`
- `C2`: `services/cdc-location-service/src/main/java/com/pmart/cdc/location/api/InternalController.java`
- `C3`: `services/cdc-location-service/src/main/java/com/pmart/cdc/location/api/LocationsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /cdcs/{cdcId}/locations` | `listLocations / C3:97` |
| I | `POST /cdcs/{cdcId}/locations` | `createLocation / C3:127` |
| I | `GET /cdcs/{cdcId}/aisle-pick-methods` | `listAislePickMethods / C3:51` |
| I | `POST /cdcs/{cdcId}/aisle-pick-methods` | `setAislePickMethods / C3:72` |
| I | `POST /internal/location-lookups` | `lookupLocations / C2:74` |
| I | `POST /internal/location-batches` | `createLocationBatch / C2:48` |
| I | `GET /cdcs/{cdcId}/locations/{locationCode}` | `getLocation / C3:138` |
| I | `POST /cdcs/{cdcId}/locations/{locationCode}/state-changes` | `changeLocationState / C3:143` |
| C | `POST /internal/putaway-candidates` | `computePutawayCandidates` |
| I | `POST /internal/space-reservations` | `createSpaceReservation / C2:104` |
| I | `GET /internal/space-reservations/{reservationId}` | `getSpaceReservation / C2:131` |
| I | `POST /internal/space-reservations/{reservationId}/releases` | `releaseSpaceReservation / C2:137` |
| I | `POST /internal/pick-face-settings` | `setPickFaceSettings / C2:162` |
| I | `GET /internal/pick-faces` | `listPickFaces / C2:184` |
| I | `POST /internal/dock-reservations` | `createDockReservation / C2:237` |
| I | `POST /internal/dock-reservations/{reservationId}/releases` | `releaseDockReservation / C2:296` |
| I | `GET /cdcs/{cdcId}/dock-reservations` | `listDockReservations / C1:29` |
| I | `GET /internal/dock-reservations/{reservationId}` | `getDockReservation / C2:290` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `LocStateChanged`: `services/cdc-location-service/src/main/java/com/pmart/cdc/location/application/LocationService.java:304`

## D. cdc-outbound-service

카테고리: 15, 16; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cdc-outbound-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `pick_move` | `V11__pick_move_staging.sql:11` |
| `worker_location` | `V12__worker_location.sql:3` |
| `task_adjustment` | `V13__task_adjustment.sql:6` |
| `wave_adjustment` | `V15__wave_adjustment.sql:7` |
| `recall_hold` | `V16__recall_hold.sql:4` |
| `shift_template` | `V18__workforce.sql:5` |
| `staffing_plan` | `V18__workforce.sql:16` |
| `shift_assignment` | `V18__workforce.sql:25` |
| `transfer` | `V2__transfer_wave_task.sql:5` |
| `transfer_line` | `V2__transfer_wave_task.sql:25` |
| `wave` | `V2__transfer_wave_task.sql:39` |
| `task` | `V2__transfer_wave_task.sql:54` |
| `task_line` | `V2__transfer_wave_task.sql:77` |
| `lpn` | `V3__lpn_departure.sql:3` |
| `lpn_content` | `V3__lpn_departure.sql:32` |
| `work_result` | `V3__lpn_departure.sql:42` |
| `departure` | `V3__lpn_departure.sql:53` |
| `departure_transfer` | `V3__lpn_departure.sql:66` |
| `departure_mismatch` | `V3__lpn_departure.sql:81` |
| `manifest_line` | `V3__lpn_departure.sql:92` |
| `pre_departure_cancel` | `V6__pre_departure_cancel.sql:7` |
| `task_line_share` | `V7__batch_picking.sql:10` |
| `region_mfc` | `V7__batch_picking.sql:32` |
| `pick_shortage_followup` | `V9__pick_shortage_followup.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/cdc-outbound-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/InternalController.java`
- `C2`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/ResultsController.java`
- `C3`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/StaffViewsController.java`
- `C4`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/TasksController.java`
- `C5`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/TransfersController.java`
- `C6`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/WavesController.java`
- `C7`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/api/WorkforceController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/transfer-intakes` | `intakeTransfer / C1:223` |
| I | `GET /internal/transfer-intakes/{trfId}` | `getTransferIntake / C1:254` |
| I | `POST /internal/transfer-intakes/{trfId}/cancellations` | `cancelTransferIntake / C1:58` |
| I | `GET /internal/transfer-intakes/{trfId}/cancellations/{requestId}` | `getTransferIntakeCancellation / C1:73` |
| I | `POST /waves` | `createWave / C6:179` |
| I | `GET /waves/{waveId}` | `getWave / C6:203` |
| I | `POST /waves/{waveId}/releases` | `releaseWave / C6:208` |
| I | `POST /waves/{waveId}/holds` | `holdWave / C6:40` |
| I | `POST /waves/{waveId}/resumptions` | `resumeWave / C6:53` |
| I | `POST /waves/{waveId}/cancellations` | `cancelWave / C6:70` |
| I | `POST /waves/{waveId}/merges` | `mergeWave / C6:83` |
| I | `POST /waves/{waveId}/splits` | `splitWave / C6:101` |
| I | `GET /waves/{waveId}/adjustments` | `listWaveAdjustments / C6:121` |
| I | `GET /cdcs/{cdcId}/tasks` | `listTasks / C4:40` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/reassignments` | `reassignTask / C3:261` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/holds` | `holdTask / C3:280` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/resumptions` | `resumeTask / C3:298` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/priority-changes` | `changeTaskPriority / C3:316` |
| I | `GET /cdcs/{cdcId}/tasks/{taskId}/adjustments` | `listTaskAdjustments / C3:336` |
| I | `GET /cdcs/{cdcId}/events` | `listCenterEvents / C3:42` |
| I | `GET /cdcs/{cdcId}/shortages` | `listCenterShortages / C3:157` |
| I | `GET /cdcs/{cdcId}/lpns` | `listCenterLpns / C3:195` |
| I | `GET /cdcs/{cdcId}/workers` | `listCenterWorkers / C3:441` |
| I | `POST /cdcs/{cdcId}/workers/{workerId}/location-scans` | `scanWorkerLocation / C3:471` |
| I | `GET /cdcs/{cdcId}/waves` | `listCenterWaves / C3:110` |
| I | `GET /cdcs/{cdcId}/transfers` | `listCenterTransfers / C3:90` |
| I | `GET /cdcs/{cdcId}/departures` | `listCenterDepartures / C3:133` |
| I | `GET /cdcs/{cdcId}/transfers/{trfId}/readiness` | `getCenterTransferReadiness / C3:151` |
| I | `GET /cdcs/{cdcId}/transfers/{trfId}` | `getCenterTransfer / C3:360` |
| I | `GET /cdcs/{cdcId}/outbound-summary` | `getOutboundSummary / C3:397` |
| I | `GET /cdcs/{cdcId}/outbound-summary/daily` | `getDailyOutboundSummary / C3:515` |
| I | `GET /cdcs/{cdcId}/worker-throughput` | `getWorkerThroughput / C3:527` |
| I | `GET /cdcs/{cdcId}/operating-metrics` | `getOperatingMetrics / C3:556` |
| I | `GET /cdcs/{cdcId}/shifts` | `listShifts / C7:33` |
| I | `GET /cdcs/{cdcId}/shift-assignments` | `listShiftAssignments / C7:54` |
| I | `POST /cdcs/{cdcId}/shift-assignments` | `assignShift / C7:67` |
| I | `POST /cdcs/{cdcId}/shift-assignments/{assignmentId}/check-ins` | `checkInShift / C7:81` |
| I | `POST /cdcs/{cdcId}/shift-assignments/{assignmentId}/check-outs` | `checkOutShift / C7:87` |
| I | `GET /cdcs/{cdcId}/staffing` | `getStaffing / C7:93` |
| I | `GET /cdcs/{cdcId}/regions` | `listRegions / C6:143` |
| I | `POST /cdcs/{cdcId}/regions` | `setRegions / C6:148` |
| I | `POST /cdcs/{cdcId}/workers/{workerId}/next-tasks` | `pullNextTask / C4:72` |
| I | `GET /cdcs/{cdcId}/workers/{workerId}/available-tasks` | `listAvailableTasks / C4:98` |
| I | `POST /cdcs/{cdcId}/workers/{workerId}/task-claims` | `claimTask / C4:127` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/starts` | `startTask / C4:139` |
| I | `GET /cdcs/{cdcId}/tasks/{taskId}` | `getTask / C4:67` |
| I | `POST /cdcs/{cdcId}/tasks/{taskId}/pick-results` | `reportPickResult / C4:151` |
| I | `POST /sorting-results` | `reportSortingResult / C2:35` |
| I | `POST /inspection-results` | `reportInspectionResult / C2:69` |
| I | `POST /loading-results` | `reportLoadingResult / C2:94` |
| I | `GET /work-results/{workResultId}` | `getWorkResult / C2:121` |
| I | `POST /internal/departure-validations` | `validateDeparture / C1:80` |
| I | `GET /internal/departure-validations/{departureId}` | `getDepartureValidation / C1:109` |
| I | `GET /internal/shipment-manifests/{trfId}` | `getShipmentManifest / C1:114` |
| I | `POST /cdcs/{cdcId}/transfers/{trfId}/pre-departure-cancellations` | `cancelBeforeDeparture / C5:28` |
| I | `GET /cdcs/{cdcId}/transfers/{trfId}/pre-departure-cancellations/{requestId}` | `getPreDepartureCancellation / C5:55` |
| I | `GET /internal/transport-feed` | `getTransportFeed / C1:311` |
| I | `GET /internal/outbound-readiness` | `getOutboundReadiness / C1:354` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `AllocationShortfall`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/infrastructure/InventoryEventConsumers.java:22`
- `OutboundDiscrepancyRaised`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/DepartureService.java:561`
- `PickShortageReported`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/TaskService.java:436`
- `PickShortageResolved`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/ShortageService.java:297`
- `TransferShipmentManifestIssued`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/DepartureService.java:641`
- `TruckDepartureValidated`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/DepartureService.java:536`
- `WaveStateChanged`: `services/cdc-outbound-service/src/main/java/com/pmart/cdc/outbound/application/WaveService.java:321`

## D. cdc-quality-service

카테고리: 17; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/cdc-quality-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `quality_hold` | `V2__holds_disposals.sql:3` |
| `quality_hold_line` | `V2__holds_disposals.sql:19` |
| `hold_release` | `V2__holds_disposals.sql:38` |
| `disposal` | `V2__holds_disposals.sql:58` |
| `disposal_execution` | `V2__holds_disposals.sql:78` |
| `recall` | `V3__recall.sql:2` |
| `recall_lot` | `V3__recall.sql:18` |
| `recall_center` | `V3__recall.sql:25` |
| `operation_restriction` | `V4__operation_restriction.sql:2` |

### API 계약과 구현 후보

계약: `contracts/openapi/cdc-quality-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/api/DisposalsController.java`
- `C2`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/api/HoldsController.java`
- `C3`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/api/OperationRestrictionsController.java`
- `C4`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/api/RecallsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /cdcs/{cdcId}/quality-holds` | `createHold / C2:37` |
| I | `GET /cdcs/{cdcId}/quality-holds` | `listHolds / C2:59` |
| I | `GET /cdcs/{cdcId}/quality-holds/{holdId}` | `getHold / C2:70` |
| I | `POST /cdcs/{cdcId}/quality-holds/{holdId}/release-requests` | `requestRelease / C2:75` |
| I | `POST /cdcs/{cdcId}/quality-holds/{holdId}/release-requests/{releaseId}/decisions` | `decideRelease / C2:88` |
| I | `POST /cdc-recalls` | `issueRecall / C4:28` |
| I | `GET /cdc-recalls` | `listRecalls / C4:46` |
| I | `GET /cdc-recalls/{recallId}` | `getRecall / C4:57` |
| I | `POST /cdcs/{cdcId}/disposal-approvals` | `requestDisposal / C1:31` |
| I | `GET /cdcs/{cdcId}/disposal-approvals` | `listDisposals / C1:46` |
| I | `GET /cdcs/{cdcId}/disposal-approvals/{disposalApprovalId}` | `getDisposalApproval / C1:61` |
| I | `POST /cdcs/{cdcId}/disposal-approvals/{disposalApprovalId}/decisions` | `decideDisposal / C1:67` |
| I | `POST /cdcs/{cdcId}/disposal-approvals/{disposalApprovalId}/executions` | `executeDisposal / C1:85` |
| C | `POST /fefo-exceptions` | `createFefoException` |
| C | `GET /fefo-exceptions/{fefoExceptionId}` | `getFefoException` |
| I | `POST /cdcs/{cdcId}/operation-restrictions` | `applyOperationRestriction / C3:31` |
| I | `GET /cdcs/{cdcId}/operation-restrictions` | `listOperationRestrictions / C3:50` |
| I | `GET /cdcs/{cdcId}/operation-restrictions/{restrictionId}` | `getOperationRestriction / C3:61` |
| I | `POST /cdcs/{cdcId}/operation-restrictions/{restrictionId}/lifts` | `liftOperationRestriction / C3:67` |
| I | `POST /internal/operation-restriction-checks` | `checkOperationRestrictions / C3:84` |
| C | `GET /lot-traces` | `getLotTrace` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `OperationRestrictionApplied`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/application/RestrictionService.java:122` (참조 2곳)
- `OperationRestrictionLifted`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/application/RestrictionService.java:165`
- `RecallIssued`: `services/cdc-quality-service/src/main/java/com/pmart/cdc/quality/application/RecallService.java:154`

## D. center-master-service

카테고리: 11; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/center-master-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `center` | `V2__centers_timetables.sql:3` |
| `center_timetable` | `V2__centers_timetables.sql:22` |
| `approval_application` | `V2__centers_timetables.sql:35` |

### API 계약과 구현 후보

계약: `contracts/openapi/center-master-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/center-master-service/src/main/java/com/pmart/center/master/api/CalendarsController.java`
- `C2`: `services/center-master-service/src/main/java/com/pmart/center/master/api/CentersController.java`
- `C3`: `services/center-master-service/src/main/java/com/pmart/center/master/api/InternalController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /centers` | `listCenters / C2:47` |
| I | `GET /centers/{centerId}` | `getCenter / C2:74` |
| I | `GET /centers/{centerId}/calendar` | `getCenterCalendar / C1:26` |
| I | `GET /internal/centers/{centerId}/calendar` | `getCenterCalendarInternal / C3:36` |
| I | `GET /internal/centers/{centerId}` | `getCenterInternal / C3:31` |
| C | `POST /internal/centers` | `applyCenterChange` |
| C | `GET /internal/centers/{centerId}/changes/{requestId}` | `getCenterChange` |
| I | `GET /mfc-pickup-points` | `listMfcPickupPoints / C2:36` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/center-master-service/src/main/java/com/pmart/center/master/application/ApprovalReceipts.java:85`
- `ApprovalDecided`: `services/center-master-service/src/main/java/com/pmart/center/master/application/CenterService.java:130`
- `CenterCalendarChanged`: `services/center-master-service/src/main/java/com/pmart/center/master/application/CenterService.java:324`
- `CenterMasterChanged`: `services/center-master-service/src/main/java/com/pmart/center/master/application/CenterService.java:253`

## D. chunking-service

카테고리: 34, 35; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/chunking-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/chunking-service/src/main/java/com/pmart/chunking/api/DocumentController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/documents` | `indexDocument / C1:29` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. claim-service

카테고리: 9; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/claim-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `claim` | `V2__claims.sql:3` |
| `claim_line` | `V2__claims.sql:34` |
| `refund_intent` | `V2__claims.sql:49` |
| `return_fee` | `V4__return_claims.sql:26` |
| `return_fee_attempt` | `V4__return_claims.sql:45` |
| `return_pickup` | `V4__return_claims.sql:55` |
| `return_fact` | `V4__return_claims.sql:72` |
| `claim_action` | `V4__return_claims.sql:81` |

### API 계약과 구현 후보

계약: `contracts/openapi/claim-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/claim-service/src/main/java/com/pmart/claim/api/ClaimMetricsController.java`
- `C2`: `services/claim-service/src/main/java/com/pmart/claim/api/ClaimsController.java`
- `C3`: `services/claim-service/src/main/java/com/pmart/claim/api/InternalController.java`
- `C4`: `services/claim-service/src/main/java/com/pmart/claim/api/RefundsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /claims` | `createClaim / C2:40` |
| I | `GET /claims` | `listClaims / C2:112` |
| I | `GET /claims/counts` | `countClaims / C2:78` |
| I | `GET /claims/{claimId}` | `getClaim / C2:107` |
| C | `POST /claims/{claimId}/decisions` | `createClaimDecision` |
| C | `GET /claims/{claimId}/decisions/{requestId}` | `getClaimDecision` |
| C | `POST /claims/{claimId}/withdrawals` | `createClaimWithdrawal` |
| C | `GET /claims/{claimId}/withdrawals/{requestId}` | `getClaimWithdrawal` |
| I | `GET /claims/{claimId}/refunds` | `listClaimRefunds / C4:23` |
| I | `GET /claims/metrics/refunds` | `getRefundMetrics / C1:26` |
| I | `POST /claims/{claimId}/fee-payment-attempts` | `createReturnFeePaymentAttempt / C2:149` |
| I | `POST /claims/{claimId}/recovery-actions` | `createReturnRecoveryAction / C2:156` |
| I | `GET /internal/accounts/{accountId}/withdrawal-eligibility` | `getWithdrawalEligibility / C3:33` |
| I | `POST /internal/claims/system-cancellations` | `createSystemCancellation / C3:54` |
| I | `POST /internal/claims/shortage-refunds` | `createShortageRefund / C3:71` |
| C | `POST /internal/claims/{claimId}/return-receipts` | `createReturnReceipt` |
| C | `GET /internal/claims/{claimId}/return-receipts/{requestId}` | `getReturnReceipt` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CancellationRequested`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:175`
- `ClaimClosed`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:228`
- `ClaimOpened`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:61`
- `DeliveryCreated`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:386`
- `DeliveryFailed`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:400`
- `OrderCancelled`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimService.java:821`
- `PaymentApproved`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnFeeService.java:135`
- `RefundIntentCreated`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:206`
- `RefundResult`: `services/claim-service/src/main/java/com/pmart/claim/application/RefundService.java:332`
- `ReturnDelivered`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:391`
- `ReturnFeePaymentRequested`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:109`
- `ReturnInspected`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:759`
- `ReturnItemReceived`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:708`
- `ReturnPickedUp`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:391` (참조 2곳)
- `ReturnPickupFailed`: `services/claim-service/src/main/java/com/pmart/claim/application/ReturnService.java:400`
- `ReturnPickupRequested`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:95`
- `ReturnRecoveryFailed`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimEvents.java:146`
- `WorkStopResult`: `services/claim-service/src/main/java/com/pmart/claim/application/ClaimService.java:859`

## D. cold-chain-service

카테고리: 22; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/cold-chain-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `POST /internal/temperature-readings` | `ingestTemperatureReadings` |
| X | `GET /internal/temperature-readings/{batchId}` | `getTemperatureReadingBatch` |
| X | `GET /excursions` | `listExcursions` |
| X | `GET /excursions/{excursionId}` | `getExcursion` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. customer-assistant-service

카테고리: 34, 37; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/customer-assistant-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `index_snapshot` | `V1__init.sql:9` |
| `index_source_file` | `V1__init.sql:29` |
| `doc_chunk` | `V1__init.sql:38` |
| `embedding_cache` | `V1__init.sql:65` |
| `customer_answer` | `V1__init.sql:78` |
| `faq_entry` | `V2__faq_entry.sql:5` |
| `faq_feedback` | `V3__faq_feedback.sql:2` |
| `knowledge_document` | `V4__knowledge_documents.sql:6` |
| `knowledge_document_version` | `V4__knowledge_documents.sql:23` |
| `knowledge_draft` | `V4__knowledge_documents.sql:39` |
| `knowledge_application` | `V4__knowledge_documents.sql:60` |
| `knowledge_reindex` | `V4__knowledge_documents.sql:73` |

### API 계약과 구현 후보

계약: `contracts/openapi/customer-assistant-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/api/CustomerAssistantController.java`
- `C2`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/api/FaqsController.java`
- `C3`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/api/InternalKnowledgeController.java`
- `C4`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/api/KnowledgeController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `GET /actuator/health` | `getCustomerAssistantHealth` |
| I | `POST /customer-assistant/questions` | `askCustomerQuestion / C1:51` |
| I | `GET /customer-assistant/questions` | `findCustomerAnswerByRequestId / C1:63` |
| I | `GET /customer-assistant/questions/{answerId}` | `getCustomerAnswer / C1:70` |
| I | `GET /customer-assistant/recent-orders` | `listRecentOrdersForChat / C1:75` |
| I | `GET /customer-assistant/faqs` | `listCustomerFaqs / C2:25` |
| I | `GET /customer-assistant/faqs/{faqId}` | `getCustomerFaq / C2:47` |
| I | `POST /customer-assistant/faqs/{faqId}/feedback` | `sendFaqFeedback / C2:57` |
| I | `GET /customer-assistant/faq-feedback` | `listFaqFeedbackStats / C2:75` |
| I | `GET /customer-assistant/knowledge-documents` | `listKnowledgeDocuments / C4:46` |
| I | `GET /customer-assistant/knowledge-documents/detail` | `getKnowledgeDocument / C4:57` |
| I | `GET /customer-assistant/knowledge-applications` | `listKnowledgeApplications / C4:69` |
| I | `GET /customer-assistant/knowledge-drafts` | `listMyKnowledgeDrafts / C4:80` |
| I | `POST /customer-assistant/knowledge-drafts` | `createKnowledgeDraft / C4:90` |
| I | `GET /customer-assistant/knowledge-drafts/{draftId}` | `getKnowledgeDraft / C4:105` |
| I | `PUT /customer-assistant/knowledge-drafts/{draftId}` | `updateKnowledgeDraft / C4:110` |
| I | `DELETE /customer-assistant/knowledge-drafts/{draftId}` | `discardKnowledgeDraft / C4:117` |
| I | `GET /internal/knowledge-documents/shared` | `listSharedKnowledgeDocuments / C3:23` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/infrastructure/ApprovalMessaging.java:61`
- `ApprovalDecided`: `services/customer-assistant-service/src/main/java/com/pmart/customerassistant/application/KnowledgeApprovals.java:61`

## D. customer-service

카테고리: 5, 6; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/customer-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `phone_verification` | `V12__phone_verification.sql:3` |
| `customer_identity` | `V13__customer_identity.sql:3` |
| `customer_withdrawal` | `V15__customer_withdrawal.sql:4` |
| `customer_wishlist_item` | `V16__customer_wishlist.sql:3` |
| `customer_restriction_history` | `V19__customer_restriction.sql:9` |
| `customer` | `V2__profile_addresses_shopping_context.sql:4; customer_profile → customer (V4__customer.sql)` |
| `customer_address` | `V2__profile_addresses_shopping_context.sql:17` |
| `shopping_context` | `V2__profile_addresses_shopping_context.sql:45` |
| `first_purchase_used` | `V3__first_purchase_used.sql:3` |
| `customer_consent` | `V6__customer_consent.sql:7` |
| `customer_consent_history` | `V6__customer_consent.sql:22` |
| `customer_order_preference` | `V7__customer_order_preference.sql:4` |
| `customer_device_consent` | `V9__device_consent.sql:7` |
| `customer_device_consent_migration` | `V9__device_consent.sql:19` |

### API 계약과 구현 후보

계약: `contracts/openapi/customer-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/customer-service/src/main/java/com/pmart/customer/api/AddressesController.java`
- `C2`: `services/customer-service/src/main/java/com/pmart/customer/api/ConsentsController.java`
- `C3`: `services/customer-service/src/main/java/com/pmart/customer/api/DeviceConsentsController.java`
- `C4`: `services/customer-service/src/main/java/com/pmart/customer/api/InternalController.java`
- `C5`: `services/customer-service/src/main/java/com/pmart/customer/api/PhoneVerificationsController.java`
- `C6`: `services/customer-service/src/main/java/com/pmart/customer/api/PreferencesController.java`
- `C7`: `services/customer-service/src/main/java/com/pmart/customer/api/ProfileController.java`
- `C8`: `services/customer-service/src/main/java/com/pmart/customer/api/StaffController.java`
- `C9`: `services/customer-service/src/main/java/com/pmart/customer/api/WishlistController.java`
- `C10`: `services/customer-service/src/main/java/com/pmart/customer/api/WithdrawalsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /me` | `getMyProfile / C7:121` |
| I | `POST /me/profile-changes` | `changeMyProfile / C7:89` |
| I | `GET /me/profile-changes/{requestId}` | `getMyProfileChange / C7:107` |
| I | `GET /me/profile-image` | `getMyProfileImage / C7:127` |
| I | `PUT /me/profile-image` | `uploadMyProfileImage / C7:44` |
| I | `DELETE /me/profile-image` | `clearMyProfileImage / C7:65` |
| I | `POST /me/profile-image/provider-restorations` | `restoreMyProviderProfileImage / C7:72` |
| I | `POST /me/phone-verifications` | `startPhoneVerification / C5:27` |
| I | `GET /me/phone-verifications/{verificationId}` | `getPhoneVerification / C5:44` |
| I | `POST /me/phone-verifications/{verificationId}/confirmations` | `confirmPhoneVerification / C5:50` |
| I | `GET /me/consents` | `listMyConsents / C2:23` |
| I | `POST /me/consent-changes` | `changeMyConsents / C2:33` |
| I | `GET /me/consent-changes/{requestId}` | `getMyConsentChange / C2:47` |
| I | `GET /me/order-preferences` | `getMyOrderPreferences / C6:23` |
| I | `PUT /me/order-preferences` | `updateMyOrderPreferences / C6:28` |
| I | `GET /me/addresses` | `listMyAddresses / C1:26` |
| I | `POST /me/addresses` | `addMyAddress / C1:35` |
| I | `GET /me/addresses/{addressId}` | `getMyAddress / C1:46` |
| I | `PATCH /me/addresses/{addressId}` | `updateMyAddress / C1:52` |
| I | `DELETE /me/addresses/{addressId}` | `deleteMyAddress / C1:71` |
| I | `POST /me/shopping-address-selections` | `selectShoppingAddress / C1:78` |
| I | `GET /me/shopping-context` | `getShoppingContext / C1:95` |
| I | `POST /guest-delivery-addresses` | `createGuestDeliveryAddress / C1:101` |
| I | `GET /guest-delivery-addresses/{guestAddressId}` | `getGuestDeliveryAddress / C1:111` |
| I | `GET /me/wishlist-items` | `listWishlistItems / C9:67` |
| I | `GET /me/wishlist-product-ids` | `listWishlistProductIds / C9:60` |
| I | `GET /product-wish-counts` | `listProductWishCounts / C9:45` |
| I | `PUT /me/wishlist-items/{productId}` | `addWishlistItem / C9:25` |
| I | `DELETE /me/wishlist-items/{productId}` | `removeWishlistItem / C9:36` |
| I | `POST /me/withdrawals` | `requestWithdrawal / C10:31` |
| I | `GET /me/withdrawals` | `listWithdrawals / C10:51` |
| I | `GET /me/withdrawals/{withdrawalId}` | `getWithdrawal / C10:61` |
| I | `POST /me/withdrawals/{withdrawalId}/revocations` | `revokeWithdrawal / C10:67` |
| I | `GET /customers` | `searchCustomersForStaff / C8:36` |
| I | `GET /customers/{customerId}` | `getCustomerForStaff / C8:71` |
| I | `POST /customers/{customerId}/pii-reveals` | `revealCustomerPiiForStaff / C8:166` |
| I | `GET /customers/{customerId}/restrictions` | `listCustomerRestrictionsForStaff / C8:92` |
| I | `POST /customers/{customerId}/restrictions` | `restrictCustomerForStaff / C8:120` |
| I | `POST /customers/{customerId}/restriction-releases` | `releaseCustomerRestrictionForStaff / C8:138` |
| I | `GET /internal/accounts/{accountId}/status` | `getAccountStatusInternal / C4:61` |
| I | `GET /device-consents` | `listDeviceConsents / C3:30` |
| I | `POST /device-consent-changes` | `changeDeviceConsents / C3:35` |
| I | `GET /consent-terms` | `listConsentTerms / C3:47` |
| I | `GET /consent-terms/{consentType}/{version}` | `getConsentTermDocument / C3:70` |
| I | `POST /internal/accounts/{accountId}/device-consent-migrations` | `migrateDeviceConsentsInternal / C4:97` |
| I | `GET /internal/accounts/{accountId}/consents` | `getAccountConsentsInternal / C4:86` |
| I | `POST /internal/accounts/{accountId}/consent-changes` | `changeAccountConsentsInternal / C4:107` |
| I | `GET /internal/accounts/{accountId}/identity` | `getAccountIdentityInternal / C4:167` |
| I | `POST /internal/accounts/{accountId}/identity-verifications` | `startIdentityVerificationInternal / C4:179` |
| I | `POST /internal/accounts/{accountId}/identity-verifications/{verificationId}/confirmations` | `confirmIdentityVerificationInternal / C4:201` |
| I | `GET /internal/accounts/{accountId}/review-author` | `getReviewAuthorInternal / C4:124` |
| I | `GET /internal/accounts/{accountId}/shopping-context` | `getShoppingContextInternal / C4:137` |
| I | `GET /internal/accounts/{accountId}/first-purchase-checks` | `checkFirstPurchaseInternal / C4:46` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CustomerAuthenticated`: `services/customer-service/src/main/java/com/pmart/customer/application/ProfileService.java:60`
- `CustomerConsentChanged`: `services/customer-service/src/main/java/com/pmart/customer/application/ConsentService.java:401`
- `CustomerIdentityVerified`: `services/customer-service/src/main/java/com/pmart/customer/application/IdentityService.java:266`
- `CustomerProfanityDetected`: `services/customer-service/src/main/java/com/pmart/customer/application/RestrictionService.java:41`
- `CustomerRestricted`: `services/customer-service/src/main/java/com/pmart/customer/application/RestrictionService.java:40`
- `CustomerWithdrawalCompleted`: `services/customer-service/src/main/java/com/pmart/customer/application/WithdrawalService.java:273`
- `CustomerWithdrawalRequested`: `services/customer-service/src/main/java/com/pmart/customer/application/WithdrawalService.java:196`
- `OrderCancelled`: `services/customer-service/src/main/java/com/pmart/customer/application/ProfileService.java:97`
- `OrderConfirmed`: `services/customer-service/src/main/java/com/pmart/customer/application/ProfileService.java:101`
- `ShoppingAddressChanged`: `services/customer-service/src/main/java/com/pmart/customer/application/AddressService.java:299`

## D. delivery-capacity-service

카테고리: 23; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/delivery-capacity-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `slot_hold` | `V2__slot_holds.sql:6` |
| `slot_lock` | `V2__slot_holds.sql:36` |
| `slot_hold_command` | `V2__slot_holds.sql:44` |

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-capacity-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/delivery-capacity-service/src/main/java/com/pmart/delivery/capacity/api/HoldsController.java`
- `C2`: `services/delivery-capacity-service/src/main/java/com/pmart/delivery/capacity/api/SlotsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /slots` | `listSlots / C2:27` |
| I | `POST /internal/slot-holds` | `createSlotHold / C1:35` |
| I | `GET /internal/slot-holds/{holdId}` | `getSlotHold / C1:60` |
| I | `POST /internal/slot-holds/{holdId}/confirmations` | `confirmSlotHold / C1:65` |
| I | `POST /internal/slot-holds/{holdId}/releases` | `releaseSlotHold / C1:81` |
| I | `GET /internal/slot-holds/{holdId}/confirmations/{requestId}` | `getSlotHoldConfirmation / C1:101` |
| I | `GET /internal/slot-holds/{holdId}/releases/{requestId}` | `getSlotHoldRelease / C1:108` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CapacityReduced`: `services/delivery-capacity-service/src/main/java/com/pmart/delivery/capacity/infrastructure/CapacityEventConsumers.java:18`
- `SlotCapacityReduced`: `services/delivery-capacity-service/src/main/java/com/pmart/delivery/capacity/application/CapacityReductionHandler.java:125`

## D. delivery-dispatch-optimizer

카테고리: 플랫폼/조회 보조; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-dispatch-optimizer.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `POST /internal/dispatch-plans` | `planDispatch` |
| C | `GET /health` | `health` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. delivery-dispatch-service

카테고리: 25; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/delivery-dispatch-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `list_notice` | `V14__list_notice.sql:2` |
| `invalidated_package` | `V16__invalidated_package.sql:3` |
| `delivery` | `V2__deliveries_dispatch.sql:4` |
| `dispatch_attempt` | `V2__deliveries_dispatch.sql:49` |
| `dispatch_offer` | `V2__deliveries_dispatch.sql:73` |
| `rider_rejection` | `V2__deliveries_dispatch.sql:100` |
| `assignment_cancellation` | `V4__cancellations_delays.sql:2` |
| `stopped_order` | `V5__stopped_orders.sql:3` |
| `restricted_rider` | `V7__restricted_riders.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-dispatch-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/DeliveriesController.java`
- `C2`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/DeliveryListController.java`
- `C3`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/DispatchDelaysController.java`
- `C4`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/DispatchMetricsController.java`
- `C5`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/InternalController.java`
- `C6`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/OffersController.java`
- `C7`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/api/StaffActionsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `POST /dispatch-requests` | `createDispatchRequest` |
| C | `GET /dispatch-requests/{requestId}` | `getDispatchRequest` |
| I | `GET /offers` | `listMyOffers / C6:27` |
| I | `POST /offers/{offerId}/responses` | `respondToOffer / C6:49` |
| I | `GET /offers/{offerId}` | `getOffer / C6:43` |
| I | `GET /delivery-list` | `listDeliveryList / C2:23` |
| I | `POST /delivery-list/{deliveryId}/acceptances` | `acceptFromDeliveryList / C2:33` |
| I | `GET /rider-assignments` | `listRiderAssignmentsForStaff / C1:42` |
| I | `GET /deliveries/{deliveryId}/dispatch` | `getDeliveryDispatch / C1:102` |
| I | `POST /deliveries/{deliveryId}/assignment-cancellations` | `createAssignmentCancellation / C1:116` |
| I | `GET /deliveries/{deliveryId}/assignment-cancellations/{requestId}` | `getAssignmentCancellation / C1:155` |
| I | `GET /dispatch-staff-actions` | `listDispatchStaffActions / C7:24` |
| I | `GET /dispatch-delays` | `listDispatchDelays / C3:25` |
| I | `GET /metrics/on-time-deliveries` | `listOnTimeDeliveryMetrics / C4:37` |
| I | `GET /metrics/dispatch` | `getDispatchMetrics / C4:75` |
| I | `GET /metrics/auto-cancellations` | `listAutoCancellations / C4:120` |
| C | `POST /internal/deliveries` | `createDeliveryInternal` |
| I | `GET /internal/riders/{riderId}/active-deliveries` | `getRiderActiveDeliveries / C5:157` |
| I | `GET /internal/riders/active-delivery-counts` | `getRiderActiveDeliveryCounts / C5:131` |
| I | `POST /internal/deliveries/{deliveryId}/redelivery-releases` | `releaseRedelivery / C5:56` |
| I | `POST /internal/deliveries/{deliveryId}/redelivery-cancellations` | `cancelRedelivery / C5:67` |
| I | `GET /internal/deliveries/{deliveryId}/route-points` | `getDeliveryRoutePoints / C5:110` |
| I | `GET /internal/deliveries/{deliveryId}/incident-distance` | `getDeliveryIncidentDistance / C5:43` |
| I | `GET /internal/deliveries/{deliveryId}/sequence` | `getDeliverySequence / C5:87` |
| I | `GET /internal/deliveries/{deliveryId}/assignment` | `getDeliveryAssignment / C5:99` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `DeliveryAssigned`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:172`
- `DeliveryAssignmentChanged`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:214`
- `DeliveryCancelledBeforePickup`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:195`
- `DeliveryCompleted`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ExecutionEventHandler.java:30` (참조 2곳)
- `DeliveryCreated`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:88`
- `DeliveryFailed`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ExecutionEventHandler.java:31` (참조 2곳)
- `DeliveryFailureReverted`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ExecutionEventHandler.java:35` (참조 2곳)
- `DeliveryListUpdated`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:283`
- `DispatchDelayed`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:233`
- `DispatchFailed`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:247`
- `DispatchOfferSent`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:119`
- `DispatchRequested`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:42` (참조 2곳)
- `MisdeliveryConfirmed`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/RecoveryHandler.java:31`
- `OrderCancelled`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/infrastructure/FulfillmentEventConsumers.java:32`
- `PackageHandedOver`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:46` (참조 2곳)
- `PackageInvalidated`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:47` (참조 2곳)
- `PackingFinished`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:44` (참조 2곳)
- `RedeliveryPaymentRequired`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:104`
- `ReturnDelivered`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ExecutionEventHandler.java:33`
- `ReturnPickedUp`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ExecutionEventHandler.java:32` (참조 2곳)
- `ReturnPickupFailed`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/DispatchEvents.java:272` (참조 2곳)
- `ReturnPickupRequested`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/ClaimReturnHandler.java:35`
- `RiderRestricted`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/RiderEventHandler.java:40`
- `ShipmentReady`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:43` (참조 2곳)
- `WorkStopResult`: `services/delivery-dispatch-service/src/main/java/com/pmart/delivery/dispatch/application/FulfillmentEventHandler.java:45` (참조 2곳)

## D. delivery-execution-service

카테고리: 25, 27, 36, 40; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/delivery-execution-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `earning_adjustment` | `V13__earning_adjustment.sql:3` |
| `delivery_status_correction` | `V16__status_correction.sql:3` |
| `surcharge_request` | `V17__surcharge_request.sql:3` |
| `return_handover_code` | `V20__return_handover_code.sql:3` |
| `rider_payout_result` | `V21__rider_payout_result.sql:2` |
| `rider_compensation` | `V22__rider_compensation.sql:3` |
| `invalidated_package` | `V25__invalidated_package.sql:3` |
| `misdelivery_fault` | `V27__rider_deduction.sql:3` |
| `rider_deduction` | `V27__rider_deduction.sql:12` |
| `rider_deduction_application` | `V27__rider_deduction.sql:40` |
| `rider_payout_rollover` | `V29__payout_rollover.sql:5` |
| `execution_delivery` | `V2__execution.sql:4` |
| `shipment_package` | `V2__execution.sql:28` |
| `package_handover` | `V2__execution.sql:35` |
| `execution_history` | `V2__execution.sql:47` |
| `evidence_photo` | `V2__execution.sql:59` |
| `rider_payout_escalation` | `V31__payout_escalation.sql:2` |
| `rider_payout_escalation_line` | `V32__payout_escalation_line.sql:2` |
| `help_request` | `V3__failure_help_earning.sql:17` |
| `rider_earning` | `V3__failure_help_earning.sql:32` |
| `photo_upload` | `V5__photo_upload_pending.sql:5` |
| `help_message` | `V9__help_message.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-execution-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/CompensationsController.java`
- `C2`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/DeductionsController.java`
- `C3`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/ExecutionController.java`
- `C4`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/FailureReversalsController.java`
- `C5`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/InternalController.java`
- `C6`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/MeController.java`
- `C7`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/ReturnHandoversController.java`
- `C8`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/ReturnsController.java`
- `C9`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/RiderPayoutsController.java`
- `C10`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/StaffActionsController.java`
- `C11`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/StaffController.java`
- `C12`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/api/StaffDropController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /deliveries/{deliveryId}` | `getDeliveryExecution / C3:283` |
| I | `GET /deliveries/{deliveryId}/drop-info` | `getDeliveryDropInfo / C3:348` |
| I | `GET /deliveries/{deliveryId}/drop-location` | `getDeliveryDropLocationForStaff / C12:25` |
| I | `POST /deliveries/{deliveryId}/store-arrivals` | `reportStoreArrival / C3:376` |
| I | `POST /deliveries/{deliveryId}/pickups` | `reportPickup / C3:388` |
| I | `POST /deliveries/{deliveryId}/customer-arrivals` | `reportCustomerArrival / C3:405` |
| I | `POST /deliveries/{deliveryId}/evidence-photos` | `uploadEvidencePhoto / C3:417` |
| I | `POST /deliveries/{deliveryId}/staff-evidence-photos` | `uploadStaffEvidencePhoto / C11:134` |
| I | `POST /deliveries/{deliveryId}/completions` | `reportCompletion / C3:436` |
| I | `POST /deliveries/{deliveryId}/failures` | `reportFailure / C3:103` |
| I | `POST /deliveries/{deliveryId}/failures/resume-requests` | `requestFailureResume / C3:143` |
| I | `POST /deliveries/{deliveryId}/failure-reversals` | `reverseDeliveryFailure / C4:21` |
| I | `POST /deliveries/{deliveryId}/failure-decisions` | `decideFailure / C3:163` |
| I | `GET /deliveries/{deliveryId}/help-requests` | `listHelpRequests / C3:214` |
| I | `POST /deliveries/{deliveryId}/help-requests` | `createHelpRequest / C3:185` |
| I | `GET /deliveries/{deliveryId}/help-requests/{requestId}` | `getHelpRequest / C3:224` |
| I | `GET /deliveries/{deliveryId}/help-requests/{requestId}/messages` | `listHelpRequestMessages / C3:238` |
| I | `POST /deliveries/{deliveryId}/help-requests/{requestId}/messages` | `postHelpRequestMessage / C3:249` |
| I | `POST /deliveries/{deliveryId}/help-requests/{requestId}/messages/{messageId}/maskings` | `maskHelpRequestMessage / C11:397` |
| I | `POST /deliveries/{deliveryId}/help-requests/{requestId}/resolutions` | `resolveHelpRequest / C11:382` |
| I | `POST /deliveries/{deliveryId}/returns/pickups` | `reportReturnPickup / C8:52` |
| I | `POST /deliveries/{deliveryId}/returns/store-deliveries` | `reportReturnStoreDelivery / C8:69` |
| I | `GET /riders/me/deliveries` | `listMyDeliveries / C6:86` |
| I | `GET /riders/me/earnings` | `listMyEarnings / C6:43` |
| I | `POST /deliveries/{deliveryId}/receipt-confirmations` | `confirmDeliveryReceipt / C3:52` |
| I | `POST /deliveries/{deliveryId}/surcharge-requests` | `requestSurcharge / C3:61` |
| I | `GET /surcharge-requests` | `listSurchargeRequests / C11:80` |
| I | `POST /surcharge-requests/{requestId}/decisions` | `decideSurchargeRequest / C11:98` |
| I | `GET /delivery-metrics` | `getDeliveryMetrics / C11:563` |
| I | `GET /delivery-stats` | `getDeliveryStatsForStaff / C11:118` |
| I | `GET /rider-earnings` | `listRiderEarningsForStaff / C11:184` |
| I | `GET /rider-operating-time` | `getRiderOperatingTimeForStaff / C11:218` |
| I | `GET /riders/me/operating-time` | `getMyOperatingTime / C6:107` |
| I | `GET /deliveries/counts` | `countDeliveriesForStaff / C11:250` |
| I | `GET /deliveries` | `searchDeliveriesForStaff / C11:285` |
| I | `GET /rider-earnings/adjustment-queue` | `listEarningAdjustmentQueue / C11:524` |
| I | `POST /rider-earnings/{earningId}/adjustments` | `adjustRiderEarning / C11:538` |
| I | `GET /delivery-help-requests` | `listHelpRequestsForStaff / C11:340` |
| I | `GET /delivery-staff-actions` | `listDeliveryStaffActions / C10:24` |
| I | `GET /return-handovers` | `listReturnHandovers / C7:23` |
| I | `POST /return-handovers/{deliveryId}/code-reissues` | `reissueReturnHandoverCode / C7:31` |
| I | `GET /rider-payouts` | `listRiderPayouts / C9:26` |
| I | `GET /rider-payout-rollovers` | `listRiderPayoutRollovers / C9:88` |
| I | `POST /rider-payouts/{riderId}/{payoutDate}/results` | `recordRiderPayoutResult / C9:50` |
| I | `POST /internal/rider-payouts/{riderId}/{payoutDate}/results` | `recordRiderPayoutResultInternal / C9:68` |
| I | `POST /rider-compensations` | `recordRiderCompensation / C1:25` |
| I | `GET /rider-compensations` | `listRiderCompensations / C1:34` |
| I | `GET /riders/me/compensations` | `listMyCompensations / C1:45` |
| I | `GET /rider-deductions` | `listRiderDeductions / C2:32` |
| I | `POST /rider-deductions` | `createRiderDeduction / C2:41` |
| I | `POST /rider-deductions/{deductionId}/decisions` | `decideRiderDeduction / C2:55` |
| I | `GET /riders/me/deductions` | `listMyDeductions / C2:67` |
| I | `POST /riders/me/deductions/{deductionId}/objections` | `objectMyDeduction / C2:72` |
| I | `GET /internal/riders/{riderId}/withdrawal-blockers` | `getRiderWithdrawalBlockers / C5:23` |
| I | `POST /deliveries/{deliveryId}/status-corrections` | `correctDeliveryStatus / C11:161` |
| C | `POST /internal/deliveries/{deliveryId}/status-corrections` | `createStatusCorrection` |
| C | `GET /internal/deliveries/{deliveryId}/status-corrections/{requestId}` | `getStatusCorrection` |
| I | `GET /deliveries/{deliveryId}/recovery-contact` | `getRecoveryContact / C8:32` |
| I | `GET /deliveries/{deliveryId}/evidence-photos/{photoRef}` | `getEvidencePhoto / C3:337` |
| I | `GET /deliveries/{deliveryId}/delivery-proof` | `getDeliveryProof / C3:321` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CaseAssigned`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:84` (참조 3곳)
- `CaseClosed`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:84` (참조 3곳)
- `CaseOpened`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:84` (참조 2곳)
- `CaseReopened`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:84` (참조 3곳)
- `CaseTransferred`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:84` (참조 3곳)
- `DeliveryAssigned`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:39` (참조 2곳)
- `DeliveryAssignmentChanged`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:40` (참조 2곳)
- `DeliveryCancelledBeforePickup`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:41` (참조 2곳)
- `DeliveryCompleted`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:99`
- `DeliveryCreated`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:38` (참조 2곳)
- `DeliveryFailed`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:219`
- `DeliveryFailureReverted`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:258`
- `DeliveryHeadingToCustomer`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:280`
- `DeliveryIncidentRaised`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:370`
- `DeliveryStatusCorrected`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:521`
- `HelpRequestReopened`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:339`
- `HelpRequestReplied`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:308`
- `MisdeliveryConfirmed`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:83` (참조 2곳)
- `PackageHandedOver`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:44` (참조 2곳)
- `PackageInvalidated`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:44` (참조 2곳)
- `PackingFinished`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:44` (참조 2곳)
- `PickupCompleted`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:52`
- `ReturnDelivered`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:118`
- `ReturnPickedUp`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:110`
- `ReturnPickupFailed`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:181`
- `RiderArrivedAtCustomer`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:63`
- `RiderArrivedAtStore`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:35`
- `RiderDeductionCancelled`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/RiderDeductions.java:515`
- `RiderDeductionConfirmed`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/RiderDeductions.java:515` (참조 2곳)
- `RiderDeductionScheduled`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/RiderDeductions.java:251` (참조 2곳)
- `RiderEarningRecorded`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:422`
- `RiderHelpProfanityDetected`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/HelpProfanityGuard.java:84`
- `RiderPayoutEscalated`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEvents.java:492`
- `ShipmentReady`: `services/delivery-execution-service/src/main/java/com/pmart/delivery/execution/application/ExecutionEventHandler.java:44` (참조 2곳)

## D. delivery-serviceability-service

카테고리: 23; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/delivery-serviceability-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `mapping_version` | `V2__mapping_versions.sql:5` |
| `mapping_zone` | `V2__mapping_versions.sql:24` |
| `serviceability_check` | `V2__mapping_versions.sql:36` |
| `approval_application` | `V2__mapping_versions.sql:52` |

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-serviceability-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/api/ConditionsController.java`
- `C2`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/api/GeocodingController.java`
- `C3`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/api/InternalController.java`
- `C4`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/api/MappingVersionsController.java`
- `C5`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/api/ServiceabilityController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /serviceability-versions` | `createServiceabilityVersion / C4:29` |
| I | `GET /serviceability-versions/{version}` | `getServiceabilityVersionForOperator / C4:40` |
| I | `POST /serviceability-checks` | `createServiceabilityCheck / C5:34` |
| I | `GET /serviceability-checks/{checkId}` | `getServiceabilityCheck / C5:55` |
| I | `GET /delivery-conditions` | `getDeliveryConditions / C1:30` |
| I | `GET /address-geocodes` | `searchAddressGeocodes / C2:24` |
| I | `GET /address-reverse-geocodes` | `searchAddressReverseGeocodes / C2:29` |
| I | `POST /internal/address-geocodes` | `searchAddressGeocodesInternal / C3:36` |
| I | `POST /internal/zone-lookups` | `lookupZonesInternal / C3:48` |
| I | `GET /internal/serviceability-versions/current` | `getCurrentServiceabilityVersion / C3:22` |
| I | `GET /internal/serviceability-versions/{version}` | `getServiceabilityVersion / C3:27` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/application/ServiceabilityService.java:300`
- `ApprovalDecided`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/application/ServiceabilityService.java:217`
- `ServiceabilityVersionApplied`: `services/delivery-serviceability-service/src/main/java/com/pmart/delivery/serviceability/application/ServiceabilityService.java:561`

## D. delivery-tracking-service

카테고리: 26; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/delivery-tracking-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `rider_location_point` | `V2__rider_locations.sql:4` |
| `rider_latest_location` | `V2__rider_locations.sql:20` |
| `rider_active_delivery` | `V3__stale_and_retention.sql:8` |
| `rider_signal` | `V3__stale_and_retention.sql:20` |
| `delivery_progress` | `V5__delivery_progress.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/delivery-tracking-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/api/ControlController.java`
- `C2`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/api/EtaController.java`
- `C3`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/api/InternalController.java`
- `C4`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/api/LocationsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /riders/me/locations` | `uploadMyLocations / C4:31` |
| I | `GET /riders/me/locations/latest` | `getMyLatestLocation / C4:59` |
| I | `GET /deliveries/{deliveryId}/eta` | `getDeliveryEta / C2:30` |
| I | `GET /deliveries/{deliveryId}/stream` | `streamDeliveryTracking / C2:40` |
| I | `GET /rider-locations` | `listRiderLocationsForControl / C1:30` |
| I | `POST /internal/distance-matrix` | `getDistanceMatrix / C3:37` |
| I | `GET /internal/rider-locations` | `listRiderLocationsInternal / C3:93` |
| I | `GET /internal/riders/{riderId}/location` | `getRiderLocationInternal / C3:84` |
| I | `GET /internal/riders/{riderId}/location-at` | `getRiderLocationAtInternal / C3:73` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `DeliveryAssigned`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:38` (참조 6곳)
- `DeliveryAssignmentChanged`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:39` (참조 5곳)
- `DeliveryCancelledBeforePickup`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:50` (참조 3곳)
- `DeliveryCompleted`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:46` (참조 3곳)
- `DeliveryCreated`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:37` (참조 2곳)
- `DeliveryEtaUpdated`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/EtaService.java:201`
- `DeliveryFailed`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:48` (참조 3곳)
- `DeliveryFailureReverted`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:45` (참조 4곳)
- `DeliveryReceiptCheckRequested`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ReceiptCheck.java:96`
- `DeliveryStatusCorrected`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:44` (참조 2곳)
- `PickupCompleted`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:41` (참조 4곳)
- `ReturnDelivered`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:47` (참조 3곳)
- `ReturnPickedUp`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:42` (참조 4곳)
- `ReturnPickupFailed`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:49` (참조 3곳)
- `RiderApproachingCustomer`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ApproachWatch.java:149`
- `RiderArrivedAtCustomer`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:43` (참조 2곳)
- `RiderArrivedAtStore`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/ProgressService.java:40` (참조 2곳)
- `RiderLocationStale`: `services/delivery-tracking-service/src/main/java/com/pmart/delivery/tracking/application/RiderWatch.java:157`

## D. demand-planning-service

카테고리: 18; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/demand-planning-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `GET /forecasts` | `getForecasts` |
| X | `POST /manual-demands` | `createManualDemand` |
| X | `GET /manual-demands/{manualDemandId}` | `getManualDemand` |
| X | `POST /forecast-runs` | `createForecastRun` |
| X | `GET /forecast-runs/{forecastRunId}` | `getForecastRun` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. embedding-service

카테고리: 34, 37; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/embedding-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `embedding_cache` | `V1__init.sql:6` |
| `chunk_vector` | `V1__init.sql:17` |

### API 계약과 구현 후보

계약: `contracts/openapi/embedding-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/embedding-service/src/main/java/com/pmart/embedding/api/EmbeddingJobController.java`
- `C2`: `services/embedding-service/src/main/java/com/pmart/embedding/api/VectorSearchController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/embedding-jobs` | `enqueueEmbeddingJob / C1:33` |
| I | `POST /internal/vector-searches` | `vectorSearch / C2:31` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. employee-auth-service

카테고리: 29; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/employee-auth-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `employee_account` | `V1__employee_auth.sql:6` |
| `employee_account_change` | `V1__employee_auth.sql:20` |
| `employee_identity` | `V1__employee_auth.sql:38` |
| `login_attempt` | `V1__employee_auth.sql:49` |
| `login_ticket` | `V1__employee_auth.sql:65` |
| `employee_session` | `V1__employee_auth.sql:79` |
| `employee_refresh_token` | `V1__employee_auth.sql:98` |
| `employee_grant` | `V4__employee_grant.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/employee-auth-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/DevMintController.java`
- `C2`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/DevTokenController.java`
- `C3`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/EmployeesController.java`
- `C4`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/InternalController.java`
- `C5`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/KeysController.java`
- `C6`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/LoginsController.java`
- `C7`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/RolesController.java`
- `C8`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/api/TokensController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /employee-auth/logins` | `startEmployeeLogin / C6:36` |
| I | `GET /employee-auth/logins/callback` | `completeEmployeeLogin / C6:57` |
| I | `POST /employee-auth/tokens` | `exchangeLoginTicket / C8:47` |
| I | `POST /employee-auth/tokens/refresh` | `refreshEmployeeTokens / C8:72` |
| I | `POST /employee-auth/tokens/refresh/{sessionId}` | `refreshEmployeeTokensWithCookie / C8:84` |
| I | `POST /employee-auth/logouts` | `employeeLogout / C8:107` |
| I | `GET /employee-auth/sessions/current` | `getCurrentEmployeeSession / C8:123` |
| I | `GET /employee-auth/employees/{operatorId}` | `getEmployee / C3:41` |
| I | `PUT /employee-auth/employees/{operatorId}` | `putEmployee / C3:58` |
| I | `POST /employee-auth/employees/{operatorId}/grant-revocations` | `revokeEmployeeGrant / C3:46` |
| I | `GET /employee-auth/roles` | `listEmployeeRoles / C7:21` |
| I | `GET /internal/roles` | `listEmployeeRolesInternal / C4:31` |
| I | `GET /internal/employees/{operatorId}/grants` | `getEmployeeGrantsInternal / C4:47` |
| I | `POST /internal/keycloak-logouts` | `receiveKeycloakLogout / C6:67` |
| I | `GET /internal/jwks` | `getEmployeeJwks / C5:25` |
| I | `POST /internal/dev-token-exchange` | `exchangeDevToken / C2:31` |
| I | `POST /internal/dev-tokens` | `mintDevToken / C1:31` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/GrantApprovalHandler.java:318`
- `ApprovalDecided`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/GrantApprovalHandler.java:79`
- `EmployeeAffiliationChanged`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/EmployeeEventHandler.java:45` (참조 2곳)
- `EmployeeLeft`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/EmployeeEventHandler.java:44` (참조 3곳)
- `EmployeeRegistered`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/EmployeeEventHandler.java:41` (참조 2곳)
- `EmployeeReinstated`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/EmployeeEventHandler.java:43` (참조 2곳)
- `EmployeeSuspended`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/EmployeeEventHandler.java:42` (참조 2곳)
- `GrantApplied`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/GrantApprovalHandler.java:296`
- `GrantEnded`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/GrantEnds.java:59`
- `SubjectBlocked`: `services/employee-auth-service/src/main/java/com/pmart/employeeauth/application/SubjectBlocks.java:78`

## D. fleet-service

카테고리: 20; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/fleet-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `carrier` | `V2__fleet.sql:2` |
| `vehicle` | `V2__fleet.sql:10` |
| `driver` | `V2__fleet.sql:27` |
| `fleet_reservation` | `V2__fleet.sql:38` |

### API 계약과 구현 후보

계약: `contracts/openapi/fleet-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/fleet-service/src/main/java/com/pmart/fleet/api/CarriersController.java`
- `C2`: `services/fleet-service/src/main/java/com/pmart/fleet/api/DriversController.java`
- `C3`: `services/fleet-service/src/main/java/com/pmart/fleet/api/InternalController.java`
- `C4`: `services/fleet-service/src/main/java/com/pmart/fleet/api/VehiclesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /carriers` | `listCarriers / C1:24` |
| I | `POST /carriers` | `createCarrier / C1:31` |
| I | `GET /vehicles` | `listVehicles / C4:28` |
| I | `POST /vehicles` | `createVehicle / C4:52` |
| I | `GET /vehicles/{vehicleId}` | `getVehicle / C4:47` |
| I | `POST /vehicles/{vehicleId}/changes` | `changeVehicle / C4:69` |
| I | `GET /drivers` | `listDrivers / C2:25` |
| I | `POST /drivers` | `createDriver / C2:37` |
| I | `GET /drivers/{driverId}` | `getDriver / C2:32` |
| I | `POST /internal/reservations` | `createReservation / C3:22` |
| I | `GET /internal/reservations/{reservationId}` | `getReservation / C3:35` |
| I | `POST /internal/reservations/{reservationId}/releases` | `releaseReservation / C3:40` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. fulfillment-routing-service

카테고리: 플랫폼/조회 보조; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/fulfillment-routing-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `POST /internal/fulfillment-decisions` | `createFulfillmentDecision` |
| C | `GET /internal/fulfillment-decisions/{decisionId}` | `getFulfillmentDecision` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. hr-service

카테고리: 28; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/hr-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `employee` | `V1__hr.sql:4` |
| `employee_no_counter` | `V1__hr.sql:39` |
| `provisioning` | `V1__hr.sql:46` |
| `requested_grant` | `V1__hr.sql:61` |
| `employee_change` | `V1__hr.sql:79` |
| `hq_department` | `V3__hr_hq_department.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/hr-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/hr-service/src/main/java/com/pmart/hr/api/DepartmentsController.java`
- `C2`: `services/hr-service/src/main/java/com/pmart/hr/api/EmployeesController.java`
- `C3`: `services/hr-service/src/main/java/com/pmart/hr/api/EmploymentController.java`
- `C4`: `services/hr-service/src/main/java/com/pmart/hr/api/InternalController.java`
- `C5`: `services/hr-service/src/main/java/com/pmart/hr/api/LabelsController.java`
- `C6`: `services/hr-service/src/main/java/com/pmart/hr/api/ProvisioningController.java`
- `C7`: `services/hr-service/src/main/java/com/pmart/hr/api/SelfController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /hr/employees` | `registerEmployee / C2:33` |
| I | `GET /hr/employees` | `listEmployees / C2:42` |
| I | `GET /hr/employees/counts` | `countEmployees / C2:81` |
| I | `GET /hr/employees/me` | `getMyEmployee / C7:20` |
| I | `GET /hr/employees/{operatorId}` | `getEmployee / C2:102` |
| I | `POST /hr/employees/{operatorId}/affiliation-changes` | `changeAffiliation / C2:107` |
| I | `POST /hr/employees/{operatorId}/grant-requests` | `requestEmployeeGrants / C3:41` |
| I | `POST /hr/employees/{operatorId}/suspensions` | `suspendEmployee / C3:24` |
| I | `POST /hr/employees/{operatorId}/reinstatements` | `reinstateEmployee / C3:59` |
| I | `POST /hr/employees/{operatorId}/departures` | `departEmployee / C3:78` |
| I | `POST /hr/employees/{operatorId}/invite-resends` | `resendInvite / C6:26` |
| I | `POST /hr/employees/{operatorId}/provisioning-retries` | `retryProvisioning / C6:33` |
| I | `POST /hr/employees/{operatorId}/mailbox-password-resets` | `resetMailboxPassword / C6:40` |
| I | `GET /hr/employee-labels` | `getEmployeeLabels / C5:22` |
| I | `GET /hr/departments` | `listDepartments / C1:23` |
| I | `PUT /hr/departments/{code}` | `putDepartment / C1:30` |
| I | `GET /internal/employee-names` | `getEmployeeNamesInternal / C4:22` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApprovalDecided`: `services/hr-service/src/main/java/com/pmart/hr/application/GrantDecisions.java:33`
- `EmployeeAffiliationChanged`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:106`
- `EmployeeLeft`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:119`
- `EmployeeRegistered`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:45`
- `EmployeeReinstated`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:125`
- `EmployeeSuspended`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:117`
- `GrantRequested`: `services/hr-service/src/main/java/com/pmart/hr/application/EmployeeEvents.java:85`

## D. integration-service

카테고리: 34, 35; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/integration-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/integration-service/src/main/java/com/pmart/integration/application/DocsWebhookFlow.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| SI | `POST /internal/docs-webhook` | `receiveDocsWebhook / C1:60` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. mail-provisioner

카테고리: 플랫폼/조회 보조; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/mail-provisioner.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| C | `POST /internal/mailboxes` | `createMailbox` |
| C | `GET /internal/mailboxes/{address}` | `getMailbox` |
| C | `POST /internal/mailboxes/{address}/disable` | `disableMailbox` |
| C | `POST /internal/mailboxes/{address}/enable` | `enableMailbox` |
| C | `PUT /internal/mailboxes/{address}/password` | `setMailboxPassword` |
| C | `POST /internal/mailbox-password-changes` | `changeMailboxPassword` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. mfc-capacity-service

카테고리: 16; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-capacity-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `mfc_worker_break` | `V10__worker_break.sql:2` |
| `assignment_plan_input` | `V13__plan_input.sql:4` |
| `hr_employee` | `V15__worker_by_grant.sql:6` |
| `mfc_worker_grant` | `V15__worker_by_grant.sql:19` |
| `mfc_break_pin` | `V17__break_pin_auto_break.sql:3` |
| `mfc_break_pin_failure` | `V17__break_pin_auto_break.sql:12` |
| `mfc_staff_contact` | `V18__staff_contacts.sql:3` |
| `count_window_setting` | `V20__count_windows.sql:4` |
| `capacity_window` | `V2__capacity_holds.sql:6` |
| `capacity_hold` | `V2__capacity_holds.sql:15` |
| `task_assignment` | `V3__task_assignments.sql:3` |
| `operation_restriction` | `V4__operation_restrictions.sql:3` |
| `mfc_worker` | `V5__workers.sql:3` |
| `mfc_worker_duty` | `V5__workers.sql:16` |
| `mfc_worker_state_change` | `V5__workers.sql:29` |
| `mfc_worker_shift` | `V5__workers.sql:43` |
| `assignment_plan` | `V6__assignment_plans.sql:3` |
| `assignment_plan_item` | `V6__assignment_plans.sql:25` |
| `assignment_plan_unassigned` | `V6__assignment_plans.sql:39` |
| `unloading_bay_reservation` | `V8__unloading_bays.sql:2` |
| `mfc_worker_qualification` | `V9__qualification_daily_crew.sql:7` |
| `mfc_worker_day` | `V9__qualification_daily_crew.sql:25` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-capacity-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/AssignmentsController.java`
- `C2`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/CapacityController.java`
- `C3`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/CountWindowsController.java`
- `C4`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/ReceivingController.java`
- `C5`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/RestrictionsController.java`
- `C6`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/StaffContactsController.java`
- `C7`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/WorkActivitiesController.java`
- `C8`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/WorkerPositionsController.java`
- `C9`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/api/WorkersController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /internal/capacity-snapshots` | `getCapacitySnapshot / C2:109` |
| I | `POST /internal/capacity-holds` | `holdCapacity / C2:40` |
| I | `GET /internal/capacity-holds/{holdId}` | `getCapacityHold / C2:61` |
| I | `POST /internal/capacity-holds/{holdId}/confirmations` | `confirmCapacityHold / C2:77` |
| I | `POST /internal/capacity-holds/{holdId}/releases` | `releaseCapacityHold / C2:90` |
| I | `GET /internal/receiving-capabilities` | `getReceivingCapabilities / C4:32` |
| I | `POST /internal/unloading-bay-reservations` | `reserveUnloadingBay / C4:57` |
| I | `GET /internal/unloading-bay-reservations/{bayReservationId}` | `getUnloadingBayReservation / C4:73` |
| I | `DELETE /internal/unloading-bay-reservations/{bayReservationId}` | `cancelUnloadingBayReservation / C4:88` |
| I | `GET /assignments` | `listAssignments / C1:223` |
| I | `POST /assignments` | `assignTask / C1:200` |
| I | `POST /assignments/{taskId}/releases` | `releaseAssignmentBySupervisor / C1:266` |
| I | `GET /assignments/history` | `listAssignmentHistory / C1:288` |
| I | `GET /assignment-plans` | `listAssignmentPlans / C1:81` |
| I | `POST /assignment-plans` | `createAssignmentPlan / C1:64` |
| I | `GET /assignment-plans/{planId}` | `getAssignmentPlan / C1:99` |
| I | `GET /assignment-plans/{planId}/input` | `getAssignmentPlanInput / C1:112` |
| I | `POST /assignment-plans/{planId}/commits` | `commitAssignmentPlan / C1:105` |
| I | `GET /operation-restrictions` | `listOperationRestrictions / C5:67` |
| I | `POST /operation-restrictions` | `applyOperationRestriction / C5:33` |
| I | `GET /operation-restrictions/{restrictionId}` | `getOperationRestriction / C5:62` |
| I | `DELETE /operation-restrictions/{restrictionId}` | `liftOperationRestriction / C5:51` |
| I | `GET /mfcs/{mfcId}/workers` | `listWorkers / C9:164` |
| I | `POST /mfcs/{mfcId}/workers` | `registerWorker / C9:140` |
| I | `GET /mfcs/{mfcId}/workers/{workerId}` | `getWorker / C9:217` |
| I | `GET /mfcs/{mfcId}/worker-positions` | `listWorkerPositions / C8:26` |
| I | `GET /mfcs/{mfcId}/workers/{workerId}/activities` | `listWorkerActivities / C7:26` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/next-tasks` | `pullNextTask / C9:48` |
| I | `GET /mfcs/{mfcId}/workers/{workerId}/available-tasks` | `listAvailableTasks / C9:67` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/task-claims` | `claimTask / C9:91` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/qualification-changes` | `changeWorkerQualification / C9:482` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/day-enrollments` | `enrollWorkerDay / C9:505` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/breaks` | `startWorkerBreak / C9:416` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/breaks/current/end` | `endWorkerBreak / C9:461` |
| I | `POST /internal/pick-routes` | `planPickRoute / C1:39` |
| I | `POST /internal/assignments/{taskId}/releases` | `releaseTaskAssignment / C1:250` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/duty-changes` | `changeWorkerDuty / C9:256` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/state-changes` | `changeWorkerState / C9:277` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/speed-changes` | `changeWorkerSpeed / C9:354` |
| I | `GET /mfcs/{mfcId}/staff-names` | `getStaffNames / C9:198` |
| I | `GET /mfcs/{mfcId}/break-pin` | `getBreakPin / C9:434` |
| I | `PUT /mfcs/{mfcId}/break-pin` | `setBreakPin / C9:441` |
| I | `GET /mfcs/{mfcId}/count-windows` | `getCountWindows / C3:24` |
| I | `PUT /mfcs/{mfcId}/count-windows` | `replaceCountWindows / C3:29` |
| I | `GET /mfcs/{mfcId}/staff-contacts` | `listStaffContacts / C6:25` |
| I | `GET /mfcs/{mfcId}/staff-contacts/me` | `getMyStaffContact / C6:32` |
| I | `PUT /mfcs/{mfcId}/staff-contacts/me` | `putMyStaffContact / C6:37` |
| I | `GET /mfcs/{mfcId}/workers/{workerId}/shifts` | `listWorkerShifts / C9:317` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/shifts` | `addWorkerShift / C9:295` |
| I | `POST /mfcs/{mfcId}/workers/{workerId}/shifts/{shiftId}/cancellations` | `cancelWorkerShift / C9:334` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `AssignmentPublished`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/AssignmentService.java:1079`
- `AssignmentReleased`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/AssignmentService.java:1326`
- `CapacityReduced`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/RestrictionService.java:233`
- `EmployeeLeft`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:44` (참조 2곳)
- `EmployeeRegistered`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:44` (참조 3곳)
- `EmployeeReinstated`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:44`
- `EmployeeSuspended`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:44` (참조 2곳)
- `GrantApplied`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:67`
- `GrantEnded`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/HrLinkService.java:67` (참조 2곳)
- `OperationRestrictionApplied`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/RestrictionService.java:121`
- `OperationRestrictionLifted`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/RestrictionService.java:162`
- `TaskProgressed`: `services/mfc-capacity-service/src/main/java/com/pmart/mfc/capacity/application/AssignmentService.java:1125`

## D. mfc-fulfillment-service

카테고리: 15; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-fulfillment-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `task_pick_route` | `V11__pick_route.sql:3` |
| `manual_retry` | `V14__pending_lists.sql:12` |
| `order_display_number` | `V15__label_numbers.sql:12` |
| `line_shortage` | `V16__line_shortage_metrics.sql:3` |
| `handover_code_attempt` | `V19__handover_code_4.sql:9` |
| `task_control` | `V22__task_supervisor_control.sql:6` |
| `order_work_stop` | `V2__order_work_stop.sql:4` |
| `work_order` | `V3__work_orders.sql:7` |
| `work_order_version` | `V3__work_orders.sql:26` |
| `shipment` | `V3__work_orders.sql:44` |
| `shipment_line` | `V3__work_orders.sql:59` |
| `task` | `V3__work_orders.sql:72` |
| `task_line` | `V3__work_orders.sql:92` |
| `task_start` | `V4__task_execution_and_packages.sql:18` |
| `task_execution` | `V4__task_execution_and_packages.sql:33` |
| `package` | `V4__task_execution_and_packages.sql:55` |
| `delivery_assignment` | `V6__package_handover.sql:5` |
| `package_handover` | `V6__package_handover.sql:31` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-fulfillment-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/HandoversController.java`
- `C2`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/MetricsController.java`
- `C3`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/OperationsController.java`
- `C4`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/ShipmentsController.java`
- `C5`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/TasksController.java`
- `C6`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/WorkActivitiesController.java`
- `C7`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/api/WorkOrdersController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/work-orders` | `confirmOrder / C7:74` |
| I | `GET /internal/work-orders` | `findWorkOrderByOrder / C7:151` |
| I | `GET /internal/work-orders/{fulfillmentId}` | `getWorkOrder / C7:146` |
| C | `POST /internal/work-orders/{fulfillmentId}/stop-requests` | `stopWork` |
| C | `GET /internal/work-orders/{fulfillmentId}/stop-requests/{stopRequestId}` | `getStopRequest` |
| I | `POST /internal/work-orders/{fulfillmentId}/shortage-resolutions` | `resolveShortage / C7:44` |
| I | `POST /internal/work-orders/{fulfillmentId}/reschedules` | `rescheduleWorkOrder / C7:120` |
| I | `POST /internal/stop-requests` | `stopOrderWork / C7:156` |
| I | `POST /internal/stop-requests/{stopRequestId}/retries` | `retryOrderStopRequest / C7:174` |
| I | `GET /internal/stop-requests/{stopRequestId}` | `getOrderStopRequest / C7:190` |
| I | `GET /tasks` | `listTasks / C5:78` |
| I | `GET /tasks/{taskId}` | `getTask / C5:124` |
| I | `POST /tasks/{taskId}/releases` | `releaseTask / C5:411` |
| I | `POST /tasks/{taskId}/blocks` | `blockTask / C5:422` |
| I | `POST /tasks/{taskId}/unblocks` | `unblockTask / C5:436` |
| I | `POST /tasks/{taskId}/partial-closes` | `partialCloseTask / C5:455` |
| I | `GET /tasks/{taskId}/controls` | `listTaskControls / C5:469` |
| I | `POST /tasks/{taskId}/starts` | `startTask / C5:230` |
| I | `GET /tasks/{taskId}/starts/{requestId}` | `getTaskStart / C5:260` |
| I | `GET /tasks/{taskId}/executions` | `listTaskExecutions / C5:341` |
| I | `POST /tasks/{taskId}/executions` | `recordTaskExecution / C5:275` |
| I | `GET /tasks/{taskId}/executions/{executionId}` | `getTaskExecution / C5:335` |
| I | `GET /shipments/promise-summary` | `getShipmentPromiseSummary / C4:363` |
| I | `GET /shipments/{shipmentId}` | `getShipment / C4:242` |
| I | `GET /shortages` | `listShortages / C2:157` |
| I | `GET /metrics/picking-lines` | `getPickingLineMetrics / C2:72` |
| I | `GET /metrics/picking-lines/by-sku` | `getPickingLineMetricsBySku / C2:102` |
| I | `GET /metrics/ship-promises` | `getShipPromiseMetrics / C2:47` |
| I | `GET /shipments` | `listCenterShipments / C4:49` |
| I | `POST /shipments/{shipmentId}/dispatch-requests` | `requestDispatch / C4:275` |
| I | `POST /shipments/{shipmentId}/packages` | `sealPackage / C4:209` |
| I | `GET /packages` | `listPackagesToCheck / C1:167` |
| I | `POST /packages/{packageId}/staging` | `stagePackage / C4:294` |
| I | `GET /packages/{packageId}` | `getPackage / C4:236` |
| I | `POST /packages/handover-code-authorizations` | `authorizeHandoverByCode / C1:40` |
| I | `POST /packages/{packageId}/handover-authorizations` | `authorizePackageHandover / C1:54` |
| I | `POST /packages/{packageId}/handover-commits` | `commitPackageHandover / C1:84` |
| I | `GET /packages/{packageId}/handover-resolution` | `getHandoverResolution / C1:143` |
| I | `POST /packages/{packageId}/handover-checks` | `checkPackageHandover / C1:149` |
| I | `POST /internal/package-handovers/{handoverId}/retries` | `retryPackageHandover / C1:114` |
| I | `GET /work-orders` | `getOrderFulfillment / C3:50` |
| I | `GET /stop-requests` | `listFailedStopRequests / C3:153` |
| I | `GET /package-handovers` | `listRejectedHandovers / C3:180` |
| I | `POST /shipments/{shipmentId}/repackings` | `regroupPackages / C4:157` |
| I | `POST /packages/{packageId}/repackings` | `repackPackage / C4:185` |
| I | `GET /internal/work-activities` | `listWorkActivities / C6:25` |
| I | `GET /internal/worker-last-locations` | `listWorkerLastLocations / C6:47` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `AssignmentPublished`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/infrastructure/AssignmentEventConsumers.java:32`
- `DeliveryAssigned`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/HandoverService.java:474`
- `DeliveryAssignmentChanged`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/HandoverService.java:486`
- `DeliveryCancelledBeforePickup`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/HandoverService.java:499`
- `DeliveryCreated`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/HandoverService.java:468`
- `DispatchRequested`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:204`
- `LineShortageReported`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:169`
- `OrderConfirmed`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/infrastructure/OrderEventConsumers.java:18`
- `PackageHandedOver`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:274`
- `PackageInvalidated`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:316`
- `PackingFinished`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:233`
- `PreparationStarted`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:116`
- `ReservationBlocked`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/TaskService.java:670`
- `ShipmentReady`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:248`
- `TaskProgressed`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/FulfillmentEvents.java:71` (참조 2곳)
- `WorkAccepted`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/WorkOrderService.java:540`
- `WorkRejected`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/WorkOrderService.java:540`
- `WorkStopResult`: `services/mfc-fulfillment-service/src/main/java/com/pmart/mfc/fulfillment/application/WorkStopService.java:640`

## D. mfc-inbound-service

카테고리: 14, 18, 40; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-inbound-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `return_arrival` | `V10__return_arrival.sql:2` |
| `task_exception` | `V11__task_exception.sql:3` |
| `inbound_promise` | `V12__inbound_promise.sql:7` |
| `promise_receipt` | `V12__inbound_promise.sql:45` |
| `handover_sale_daily` | `V14__supply_decisions_and_recommendations.sql:16` |
| `handover_sale_seen` | `V14__supply_decisions_and_recommendations.sql:28` |
| `supply_policy` | `V14__supply_decisions_and_recommendations.sql:38` |
| `transit_closure` | `V15__transit_closure.sql:4` |
| `supply_request_transfer` | `V16__auto_supply_and_cdc_transfer.sql:8` |
| `initial_stock_load` | `V2__initial_stock_load.sql:5` |
| `initial_stock_load_line` | `V2__initial_stock_load.sql:26` |
| `inbound_task` | `V3__inbound_tasks.sql:15` |
| `inbound_task_execution` | `V3__inbound_tasks.sql:39` |
| `supply_request` | `V4__supply_requests.sql:3` |
| `move_order` | `V5__move_orders.sql:3` |
| `return_receipt` | `V7__return_receipt.sql:2` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-inbound-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/InboundPromisesController.java`
- `C2`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/InboundTasksController.java`
- `C3`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/InitialStockLoadsController.java`
- `C4`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/InternalController.java`
- `C5`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/MoveOrdersController.java`
- `C6`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/ReturnReceiptsController.java`
- `C7`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/SupplyRequestsController.java`
- `C8`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/api/WorkActivitiesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /inbound-promises` | `listInboundPromises / C1:57` |
| I | `GET /inbound-promises/{trfId}` | `getInboundPromise / C1:87` |
| I | `POST /inbound-promises/{trfId}/arrivals` | `recordArrival / C1:137` |
| I | `POST /inbound-promises/{trfId}/closures` | `closeInboundPromise / C1:96` |
| I | `POST /inbound-promises/{trfId}/receipts` | `recordReceipt / C1:157` |
| I | `GET /inbound-promises/{trfId}/receipts/{receiptId}` | `getReceipt / C1:132` |
| I | `GET /supply-requests` | `listSupplyRequests / C7:64` |
| I | `POST /supply-requests` | `createSupplyRequest / C7:55` |
| I | `GET /supply-requests/{supplyRequestId}` | `getSupplyRequest / C7:88` |
| I | `PATCH /supply-requests/{supplyRequestId}` | `updateSupplyRequest / C7:93` |
| I | `POST /supply-requests/{supplyRequestId}/withdrawals` | `withdrawSupplyRequest / C7:103` |
| I | `POST /supply-requests/{supplyRequestId}/approvals` | `approveSupplyRequest / C7:121` |
| I | `POST /supply-requests/{supplyRequestId}/rejections` | `rejectSupplyRequest / C7:148` |
| I | `GET /supply-recommendations` | `listSupplyRecommendations / C7:166` |
| I | `GET /return-receipts` | `listReturnReceipts / C6:78` |
| I | `POST /return-receipts` | `recordReturnReceipt / C6:30` |
| I | `GET /return-arrivals` | `listReturnArrivals / C6:173` |
| I | `GET /return-receipts/{returnReceiptId}` | `getReturnReceipt / C6:110` |
| C | `POST /internal/initial-stock-loads` | `loadInitialStock` |
| I | `POST /internal/auto-supply-runs` | `runAutoSupply / C4:28` |
| I | `GET /internal/initial-stock-loads/{receiptId}` | `getInitialStockLoad / C4:46` |
| I | `POST /initial-stock-loads/{receiptId}/receipts` | `receiveInitialStock / C3:75` |
| I | `GET /inbound-tasks` | `listInboundTasks / C2:40` |
| I | `GET /inbound-tasks/{taskId}` | `getInboundTask / C2:57` |
| I | `POST /inbound-tasks/{taskId}/inspections` | `inspectInboundTask / C2:96` |
| I | `POST /inbound-tasks/{taskId}/putaways` | `putawayInboundTask / C2:116` |
| I | `POST /inbound-tasks/{taskId}/quarantine-moves` | `quarantineMoveInboundTask / C2:127` |
| I | `POST /inbound-tasks/{taskId}/exceptions` | `reportInboundTaskException / C2:86` |
| I | `GET /task-exceptions` | `listTaskExceptions / C5:51` |
| I | `POST /dev-initial-stock-loads` | `createDevInitialStockLoad / C3:106` |
| I | `GET /initial-stock-loads` | `listInitialStockLoads / C3:40` |
| I | `GET /move-orders` | `listMoveOrders / C5:121` |
| I | `POST /move-orders` | `createMoveOrder / C5:101` |
| I | `GET /move-orders/{moveId}` | `getMoveOrder / C5:134` |
| I | `POST /move-orders/{moveId}/pickups` | `pickUpMoveOrder / C5:140` |
| I | `POST /move-orders/{moveId}/drops` | `dropMoveOrder / C5:147` |
| I | `POST /move-orders/{moveId}/cancellations` | `cancelMoveOrder / C5:154` |
| I | `POST /move-orders/{moveId}/exceptions` | `reportMoveOrderException / C5:43` |
| I | `GET /internal/work-activities` | `listWorkActivities / C8:25` |
| I | `GET /internal/worker-last-locations` | `listWorkerLastLocations / C8:47` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApprovalDecided`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InitialStockService.java:52`
- `AssignmentPublished`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundTaskService.java:637` (참조 2곳)
- `AssignmentReleased`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundTaskService.java:629` (참조 2곳)
- `DisposalApproved`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/QuarantineReleases.java:55`
- `InboundArrivalRecorded`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:674`
- `InventoryExecutionApplied`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReplenishmentTrigger.java:21`
- `InventoryHoldExpired`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReplenishmentTrigger.java:23`
- `InventoryReleased`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReplenishmentTrigger.java:22`
- `PackageHandedOverPosted`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/HandoverSales.java:26`
- `QualityDecisionMade`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/QuarantineReleases.java:49`
- `ReceiptDiscrepancyReported`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:718`
- `ReturnDelivered`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReturnArrivals.java:71`
- `ReturnInspected`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReturnReceiptService.java:353`
- `ReturnItemReceived`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReturnReceiptService.java:340`
- `StockAdjusted`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/ReplenishmentTrigger.java:24`
- `StockHoldResolved`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/DockHoldResolutions.java:43`
- `StopArrived`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:137`
- `SupplyRequestSubmitted`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/SupplyRequestService.java:544`
- `TransferApproved`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:172`
- `TransferCancelled`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:174`
- `TransferChanged`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:173`
- `TransferDeparted`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:175`
- `TransferShipmentManifestIssued`: `services/mfc-inbound-service/src/main/java/com/pmart/mfc/inbound/application/InboundPromises.java:176`

## D. mfc-inventory-service

카테고리: 13, 18; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-inventory-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `count_session` | `V10__count_sessions.sql:6` |
| `reservation_location_allocation` | `V11__location_allocation.sql:4` |
| `move_allocation` | `V13__stock_moves.sql:13` |
| `sku_category` | `V14__shelf_category.sql:5` |
| `replenishment_policy` | `V15__replenishment.sql:3` |
| `unshippable_lot_alert` | `V16__unshippable_lot_alert.sql:3` |
| `inventory_snapshot_publication` | `V17__snapshot_publication.sql:2` |
| `count_plan` | `V24__count_plan.sql:4` |
| `stock_exception_report` | `V25__stock_exception_report.sql:4` |
| `lot_sale_hold` | `V26__lot_sale_hold.sql:5` |
| `count_found_item` | `V28__count_found_item.sql:5` |
| `sku_projection` | `V2__sku_projection_and_handling.sql:8` |
| `center_sku_handling` | `V2__sku_projection_and_handling.sql:26` |
| `center_sku_handling_history` | `V2__sku_projection_and_handling.sql:38` |
| `high_turnover_sku` | `V30__high_turnover_sku.sql:4` |
| `stock_stream_event` | `V31__stock_stream_event.sql:4` |
| `low_stock_basis` | `V32__low_stock_basis.sql:3` |
| `low_stock_policy` | `V32__low_stock_basis.sql:12` |
| `low_stock_daily` | `V32__low_stock_basis.sql:23` |
| `reservation_line_lot_pin` | `V34__reservation_lot_pin.sql:3` |
| `stock_balance` | `V3__stock_ledger_and_reservations.sql:6` |
| `stock_commit` | `V3__stock_ledger_and_reservations.sql:22` |
| `stock_ledger_entry` | `V3__stock_ledger_and_reservations.sql:35` |
| `stock_receipt` | `V3__stock_ledger_and_reservations.sql:50` |
| `reservation` | `V3__stock_ledger_and_reservations.sql:61` |
| `reservation_line` | `V3__stock_ledger_and_reservations.sql:80` |
| `stock_lot` | `V4__stock_units_lots_parts.sql:6` |
| `stock_lot_balance` | `V4__stock_units_lots_parts.sql:22` |
| `stock_unit` | `V4__stock_units_lots_parts.sql:40` |
| `stock_receipt_line` | `V4__stock_units_lots_parts.sql:70` |
| `stock_execution` | `V4__stock_units_lots_parts.sql:84` |
| `reservation_part` | `V4__stock_units_lots_parts.sql:96` |
| `location_projection` | `V5__location_projection.sql:3` |
| `stock_hold` | `V8__shortage_holds.sql:5` |
| `shortage_report` | `V8__shortage_holds.sql:27` |
| `package_handover_posting` | `V9__package_handover.sql:9` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-inventory-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/CountsController.java`
- `C2`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/LotLabelsController.java`
- `C3`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/MovesController.java`
- `C4`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/PostingsController.java`
- `C5`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/QueriesController.java`
- `C6`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/ReservationsController.java`
- `C7`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/SkuHandlingsController.java`
- `C8`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/SkusController.java`
- `C9`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/StockStreamController.java`
- `C10`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/StockSummariesController.java`
- `C11`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/api/WorkActivitiesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/reservations` | `reserveInventory / C6:51` |
| I | `GET /internal/reservations/{reservationId}` | `getReservation / C6:83` |
| I | `GET /internal/reservations/{reservationId}/pick-plan` | `getPickPlan / C6:157` |
| I | `POST /internal/reservations/{reservationId}/location-allocations` | `allocateReservationLocations / C6:44` |
| I | `GET /mfcs/{mfcId}/unshippable-lots` | `listUnshippableLots / C3:241` |
| I | `GET /internal/placement-suggestions` | `suggestPlacement / C3:171` |
| I | `GET /mfcs/{mfcId}/replenishment-policies` | `listReplenishmentPolicies / C3:35` |
| I | `PUT /mfcs/{mfcId}/replenishment-policies` | `putReplenishmentPolicy / C3:44` |
| I | `DELETE /mfcs/{mfcId}/replenishment-policies` | `deleteReplenishmentPolicy / C3:61` |
| I | `POST /internal/replenishment-evaluations` | `evaluateReplenishment / C3:70` |
| I | `POST /internal/move-allocations` | `createMoveAllocation / C3:112` |
| I | `GET /internal/move-allocations/{moveId}` | `getMoveAllocation / C3:131` |
| I | `POST /internal/move-allocations/{moveId}/pickups` | `pickUpMove / C3:136` |
| I | `POST /internal/move-allocations/{moveId}/drops` | `dropMove / C3:150` |
| I | `POST /internal/move-allocations/{moveId}/cancellations` | `cancelMove / C3:164` |
| I | `POST /internal/move-allocations/{moveId}/exceptions` | `reportMoveException / C3:205` |
| I | `POST /internal/stock-exceptions` | `reportStockException / C4:271` |
| I | `POST /internal/reservations/{reservationId}/shortfall-releases` | `releaseShortfall / C6:142` |
| I | `POST /internal/reservations/{reservationId}/cancel-returns` | `cancelReturn / C6:115` |
| I | `POST /internal/reservations/{reservationId}/confirmations` | `confirmReservation / C6:214` |
| I | `POST /internal/reservations/{reservationId}/releases` | `releaseReservation / C6:249` |
| I | `POST /internal/reservations/{reservationId}/promised-date-changes` | `changeReservationPromisedDate / C6:233` |
| I | `POST /internal/receipts` | `confirmReceipt / C4:173` |
| I | `GET /internal/receipts/{receiptId}` | `getReceipt / C4:207` |
| I | `POST /internal/task-executions` | `commitTaskExecution / C4:231` |
| I | `POST /internal/package-handovers` | `commitPackageHandover / C4:88` |
| I | `POST /internal/shortage-reports` | `reportShortage / C4:131` |
| I | `POST /internal/quality-postings` | `postQualityDecision / C4:42` |
| I | `POST /internal/lot-sale-holds` | `placeLotSaleHold / C4:351` |
| I | `POST /internal/lot-sale-holds/releases` | `releaseLotSaleHold / C4:360` |
| C | `POST /internal/adjustments` | `postAdjustment` |
| I | `GET /internal/availability` | `getAvailability / C5:177` |
| I | `GET /internal/lot-availability` | `getLotAvailability / C5:208` |
| I | `GET /internal/snapshots` | `getSnapshot / C5:345` |
| I | `GET /internal/commits/{commitId}` | `getCommit / C5:237` |
| I | `GET /internal/requests/{requestId}` | `getRequestResult / C5:269` |
| I | `GET /mfcs/{mfcId}/lot-labels/{lotId}` | `getLotLabel / C2:25` |
| I | `GET /mfcs/{mfcId}/lot-numbers` | `getLotNumbers / C2:78` |
| I | `GET /mfcs/{mfcId}/lot-labels` | `listLotLabels / C2:35` |
| I | `GET /mfcs/{mfcId}/lot-resolutions` | `resolveLot / C2:30` |
| I | `GET /mfcs/{mfcId}/stock` | `getCenterStock / C5:281` |
| I | `GET /mfcs/{mfcId}/stocks` | `getCenterStocks / C5:287` |
| I | `GET /mfcs/{mfcId}/stock-units` | `listStockUnits / C5:49` |
| I | `GET /mfcs/{mfcId}/stock-ledger` | `listStockLedger / C5:398` |
| I | `GET /mfcs/{mfcId}/stock-holds` | `listStockHolds / C5:111` |
| I | `POST /mfcs/{mfcId}/stock-corrections` | `correctStock / C4:294` |
| I | `GET /mfcs/{mfcId}/count-sessions` | `listCountSessions / C1:93` |
| I | `POST /mfcs/{mfcId}/count-sessions` | `createCountSession / C1:77` |
| I | `GET /mfcs/{mfcId}/count-sessions/{sessionId}` | `getCountSession / C1:109` |
| I | `POST /mfcs/{mfcId}/count-sessions/{sessionId}/counts` | `submitCount / C1:114` |
| I | `POST /mfcs/{mfcId}/count-sessions/{sessionId}/approvals` | `decideCountSession / C1:287` |
| I | `GET /stock-summaries` | `getStockSummaries / C10:39` |
| I | `GET /stock-summaries/{mfcId}/skus` | `listStockSummarySkus / C10:60` |
| I | `POST /internal/lot-stock-republications` | `republishLotStocks / C10:140` |
| I | `PUT /internal/mfcs/{mfcId}/low-stock-basis` | `putLowStockBasis / C10:103` |
| I | `GET /stock-stream` | `streamStockChanges / C9:30` |
| I | `GET /mfcs/{mfcId}/sku-handlings` | `listSkuHandlings / C7:44` |
| I | `POST /mfcs/{mfcId}/sku-handlings` | `changeSkuHandling / C7:71` |
| I | `POST /mfcs/{mfcId}/sku-handling-batches` | `changeSkuHandlingBatch / C7:98` |
| I | `POST /internal/sku-handling-republications` | `republishSkuHandlings / C7:35` |
| I | `POST /mfcs/{mfcId}/count-sessions/{sessionId}/cancellation` | `cancelCountSession / C1:179` |
| I | `POST /mfcs/{mfcId}/count-sessions/{sessionId}/exceptions` | `reportCountException / C1:190` |
| I | `GET /mfcs/{mfcId}/count-found-items` | `listCountFoundItems / C1:51` |
| I | `GET /mfcs/{mfcId}/count-found-items/{foundId}` | `getCountFoundItem / C1:59` |
| I | `POST /mfcs/{mfcId}/count-found-items/{foundId}/resolutions` | `resolveCountFoundItem / C1:66` |
| I | `POST /mfcs/{mfcId}/count-sessions/{sessionId}/resumption` | `resumeCountSession / C1:217` |
| I | `POST /mfcs/{mfcId}/count-plans` | `createCountPlan / C1:147` |
| I | `GET /mfcs/{mfcId}/count-plans/{planId}` | `getCountPlan / C1:163` |
| I | `POST /mfcs/{mfcId}/count-plans/{planId}/cancellation` | `cancelCountPlan / C1:168` |
| I | `GET /internal/count-work` | `listCountWork / C1:228` |
| I | `GET /internal/lot-orders` | `listLotOrders / C2:109` |
| I | `GET /internal/skus` | `listSkuProjections / C8:34` |
| I | `GET /internal/skus/{sku}` | `getSkuProjection / C8:29` |
| I | `GET /internal/work-activities` | `listWorkActivities / C11:23` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `InventoryExecutionApplied`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/TaskExecutionService.java:231`
- `InventoryHoldExpired`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/ReservationService.java:666`
- `InventoryReleased`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/ReservationService.java:988`
- `InventorySnapshotPublished`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/SnapshotPublisher.java:147`
- `MfcLocationStateChanged`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/Locations.java:101`
- `MfcLotStockChanged`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/LotStockPublisher.java:32`
- `MfcReceiptPosted`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/ReceiptService.java:215`
- `PackageHandedOverPosted`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/HandoverPostingService.java:281`
- `ProductSaleStateChanged`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/SkuProjector.java:66`
- `ProductVersionPublished`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/SkuProjector.java:65`
- `ReservationBlockCleared`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/BlockedResecurer.java:196`
- `ReservationBlocked`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/ReservationService.java:1014`
- `SkuHandlingChanged`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/SkuHandlingService.java:85`
- `SkuIssued`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/SkuProjector.java:64`
- `StockAdjusted`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/CorrectionService.java:371` (참조 2곳)
- `StockHoldResolved`: `services/mfc-inventory-service/src/main/java/com/pmart/mfc/inventory/application/CorrectionService.java:336`

## D. mfc-location-service

카테고리: 12; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-location-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `location` | `V2__locations.sql:3` |
| `location_state_change` | `V2__locations.sql:34` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-location-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-location-service/src/main/java/com/pmart/mfc/location/api/LocationsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /locations` | `listLocations / C1:149` |
| I | `POST /locations` | `createLocation / C1:50` |
| I | `GET /locations/{locationId}` | `getLocation / C1:144` |
| I | `PUT /locations/{locationId}` | `updateLocation / C1:57` |
| I | `DELETE /locations/{locationId}` | `retireLocation / C1:90` |
| I | `POST /locations/{locationId}/state-changes` | `changeLocationState / C1:70` |
| I | `POST /internal/location-republications` | `republishLocations / C1:100` |
| I | `POST /internal/location-distances` | `getLocationDistances / C1:107` |
| I | `GET /locations/{locationId}/state-changes/{requestId}` | `getLocationStateChange / C1:201` |
| I | `GET /putaway-candidates` | `listPutawayCandidates / C1:175` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `MfcLocationStateChanged`: `services/mfc-location-service/src/main/java/com/pmart/mfc/location/application/LocationService.java:516`

## D. mfc-quality-service

카테고리: 17, 36; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/mfc-quality-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `quality_decision` | `V2__quality_decisions_disposals.sql:5` |
| `disposal_approval` | `V2__quality_decisions_disposals.sql:32` |
| `disposal_execution` | `V2__quality_decisions_disposals.sql:51` |
| `return_receipt_projection` | `V3__return_inspection.sql:3` |
| `return_inspection` | `V3__return_inspection.sql:14` |
| `quality_incident` | `V4__quality_incident.sql:3` |
| `quality_incident_lot` | `V4__quality_incident.sql:26` |
| `quality_evidence_photo` | `V7__evidence_photo.sql:3` |

### API 계약과 구현 후보

계약: `contracts/openapi/mfc-quality-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/DecisionsController.java`
- `C2`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/DisposalsController.java`
- `C3`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/EvidenceController.java`
- `C4`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/IncidentsController.java`
- `C5`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/ReturnInspectionsController.java`
- `C6`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/api/WorkActivitiesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /quality-decisions` | `listQualityDecisions / C1:73` |
| I | `POST /quality-decisions` | `createQualityDecision / C1:37` |
| I | `POST /quality-decisions/{qualityDecisionId}/approvals` | `approveQualityDecision / C1:56` |
| I | `GET /quality-decisions/{qualityDecisionId}` | `getQualityDecision / C1:95` |
| I | `GET /return-inspections` | `listReturnInspections / C5:65` |
| I | `POST /return-inspections` | `createReturnInspection / C5:30` |
| I | `GET /return-inspections/{returnInspectionId}` | `getReturnInspection / C5:87` |
| I | `GET /disposal-approvals` | `listDisposalApprovals / C2:68` |
| I | `POST /disposal-approvals` | `decideDisposal / C2:32` |
| I | `POST /disposal-approvals/{disposalApprovalId}/executions` | `executeDisposal / C2:54` |
| I | `GET /disposal-approvals/{disposalApprovalId}` | `getDisposalApproval / C2:90` |
| I | `GET /quality-incidents` | `listQualityIncidents / C4:32` |
| I | `POST /quality-incidents` | `createQualityIncident / C4:59` |
| I | `GET /quality-incidents/{incidentId}` | `getQualityIncident / C4:54` |
| I | `POST /quality-incidents/{incidentId}/closures` | `closeQualityIncident / C4:76` |
| I | `POST /quality-evidence-photos` | `uploadQualityEvidencePhoto / C3:30` |
| I | `GET /quality-evidence-photos/{evidenceRef}` | `getQualityEvidencePhoto / C3:52` |
| I | `GET /internal/work-activities` | `listWorkActivities / C6:23` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CaseOpened`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/IncidentService.java:282`
- `DisposalApproved`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/QualityEvents.java:106`
- `LineShortageReported`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/IncidentService.java:327` (참조 2곳)
- `QualityDecisionMade`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/QualityEvents.java:58`
- `QualityIncidentImpactAssessed`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/IncidentService.java:531`
- `ReturnInspected`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/ReturnInspectionService.java:445`
- `ReturnItemReceived`: `services/mfc-quality-service/src/main/java/com/pmart/mfc/quality/application/ReturnInspectionService.java:139`

## D. notification-service

카테고리: 32; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/notification-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `notification` | `V2__inbox.sql:3` |
| `refund_link` | `V2__inbox.sql:27` |
| `pending_refund_result` | `V2__inbox.sql:36` |
| `push_token` | `V3__push_token.sql:5` |
| `review_request` | `V4__review_request.sql:6` |
| `rider_notice` | `V5__rider_notice.sql:2` |

### API 계약과 구현 후보

계약: `contracts/openapi/notification-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/notification-service/src/main/java/com/pmart/notification/api/InboxController.java`
- `C2`: `services/notification-service/src/main/java/com/pmart/notification/api/PushTokensController.java`
- `C3`: `services/notification-service/src/main/java/com/pmart/notification/api/RiderNoticesController.java`
- `C4`: `services/notification-service/src/main/java/com/pmart/notification/api/SettingsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /me/notifications` | `listMyNotifications / C1:29` |
| I | `GET /me/notifications/{notificationId}` | `getMyNotification / C1:49` |
| I | `POST /me/notifications/{notificationId}/reads` | `markNotificationRead / C1:54` |
| I | `GET /me/notification-settings` | `getMyNotificationSettings / C4:32` |
| I | `POST /me/notification-setting-changes` | `changeMyNotificationSettings / C4:52` |
| C | `GET /me/notification-setting-changes/{requestId}` | `getMyNotificationSettingChange` |
| I | `GET /me/push-tokens` | `listMyPushTokens / C2:29` |
| I | `PUT /me/push-tokens/{deviceId}` | `registerMyPushToken / C2:36` |
| I | `DELETE /me/push-tokens/{deviceId}` | `unregisterMyPushToken / C2:45` |
| I | `POST /rider-notices` | `sendRiderNotice / C3:24` |
| I | `GET /rider-notices` | `listRiderNotices / C3:37` |
| C | `POST /internal/notification-requests` | `requestNotification` |
| C | `GET /internal/notification-requests/{requestId}` | `getNotificationRequest` |
| C | `GET /internal/notification-requests/{requestId}/deliveries` | `listNotificationDeliveries` |
| C | `GET /internal/dispatch-notification-records` | `listDispatchNotificationRecords` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CaseClosed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:510` (참조 2곳)
- `CouponIssued`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:424` (참조 2곳)
- `CustomerRestricted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:406` (참조 3곳)
- `CustomerWithdrawalCompleted`: `services/notification-service/src/main/java/com/pmart/notification/infrastructure/NotificationEventConsumers.java:127`
- `DeliveryCompleted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:269` (참조 3곳)
- `DeliveryCreated`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:253` (참조 2곳)
- `DeliveryFailed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:271` (참조 2곳)
- `DeliveryFailureReverted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:279` (참조 2곳)
- `DeliveryHeadingToCustomer`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:242` (참조 2곳)
- `DeliveryListUpdated`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:536` (참조 2곳)
- `DeliveryReceiptCheckRequested`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:372` (참조 2곳)
- `DispatchDelayed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:288` (참조 2곳)
- `DispatchOfferSent`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:156` (참조 2곳)
- `HelpRequestReplied`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:223` (참조 2곳)
- `InquiryAnswered`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:523` (참조 2곳)
- `MisdeliveryConfirmed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:493` (참조 2곳)
- `OrderCancelled`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:123` (참조 2곳)
- `OrderConfirmed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:83` (참조 2곳)
- `OrderLineQuantityChanged`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:133` (참조 2곳)
- `OrderPreparationStarted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:94` (참조 2곳)
- `PickupCompleted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:238` (참조 2곳)
- `RedeliveryPaymentRequired`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:299` (참조 2곳)
- `RefundIntentCreated`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:448` (참조 2곳)
- `RefundResult`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:467` (참조 3곳)
- `ReservationTimeChanged`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:113` (참조 2곳)
- `ReturnPickedUp`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:258` (참조 2곳)
- `ReturnPickupFailed`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:263` (참조 2곳)
- `RiderAppealDecided`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:543` (참조 2곳)
- `RiderApproachingCustomer`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:374` (참조 2곳)
- `RiderDeductionCancelled`: `services/notification-service/src/main/java/com/pmart/notification/domain/Notices.java:543` (참조 2곳)
- `RiderDeductionConfirmed`: `services/notification-service/src/main/java/com/pmart/notification/domain/Notices.java:535` (참조 2곳)
- `RiderDeductionScheduled`: `services/notification-service/src/main/java/com/pmart/notification/domain/Notices.java:515` (참조 2곳)
- `RiderEarningRecorded`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:173` (참조 2곳)
- `RiderInquiryAnswered`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:502` (참조 2곳)
- `RiderRestricted`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:557` (참조 2곳)
- `RiderWithdrawn`: `services/notification-service/src/main/java/com/pmart/notification/infrastructure/NotificationEventConsumers.java:95` (참조 2곳)
- `SlotCapacityReduced`: `services/notification-service/src/main/java/com/pmart/notification/application/NotificationService.java:381` (참조 2곳)

## D. order-orchestration-service

카테고리: 38; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/order-orchestration-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `redelivery_payment` | `V11__redelivery_payment.sql:5` |
| `time_change_saga` | `V12__time_change_saga.sql:4` |
| `checkout_saga` | `V2__checkout_saga.sql:2` |
| `saga_step` | `V2__checkout_saga.sql:41` |
| `saga_compensation` | `V2__checkout_saga.sql:59` |
| `cancellation_saga` | `V4__cancellation_saga.sql:4` |
| `fulfillment_saga` | `V5__fulfillment_saga.sql:9` |
| `fulfillment_attempt` | `V5__fulfillment_saga.sql:42` |
| `shortage_saga` | `V6__shortage_saga.sql:4` |
| `saga_manual_action` | `V7__manual_action.sql:3` |
| `saga_manual_resolution` | `V7__manual_action.sql:16` |
| `reshipment_saga` | `V8__reshipment_saga.sql:7` |

### API 계약과 구현 후보

계약: `contracts/openapi/order-orchestration-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/api/CancellationController.java`
- `C2`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/api/CheckoutController.java`
- `C3`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/api/RedeliveryPaymentsController.java`
- `C4`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/api/SagasController.java`
- `C5`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/api/TimeChangeController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /redelivery-payments` | `listRedeliveryPayments / C3:33` |
| I | `POST /redelivery-payments/{redeliveryPaymentId}/payment-attempts` | `retryRedeliveryPayment / C3:45` |
| I | `POST /redelivery-payments/{redeliveryPaymentId}/declines` | `declineRedeliveryPayment / C3:57` |
| I | `GET /internal/sagas` | `listSagas / C4:144` |
| I | `GET /internal/stuck-sagas` | `listStuckSagas / C4:274` |
| I | `GET /internal/sagas/{sagaId}` | `getSaga / C4:59` |
| I | `POST /internal/sagas/{sagaId}/manual-actions` | `createManualAction / C4:305` |
| I | `GET /internal/sagas/{sagaId}/manual-actions/{requestId}` | `getManualAction / C4:329` |
| I | `POST /internal/checkout-sagas` | `startCheckoutSaga / C2:33` |
| I | `POST /internal/cancellation-sagas` | `startCancellationSaga / C1:31` |
| I | `POST /internal/time-change-sagas` | `startTimeChangeSaga / C5:25` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CancellationRequested`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CancellationSagaService.java:136`
- `CheckoutSagaStateChanged`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:875`
- `CompensationCancelResult`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:630`
- `CompensationExecuted`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:886`
- `DeliveryFailed`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/ReshipmentSagaService.java:134`
- `LineShortageReported`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/ShortageSagaService.java:63`
- `MisdeliveryConfirmed`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/ReshipmentSagaService.java:82`
- `OrderConfirmed`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/FulfillmentSagaService.java:97`
- `PaymentApproved`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:626` (참조 2곳)
- `PaymentFailed`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:627`
- `PaymentMismatch`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:629`
- `PaymentResultUnknown`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:628`
- `ReconciliationRequired`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/CheckoutSagaService.java:620`
- `RedeliveryPaymentRequired`: `services/order-orchestration-service/src/main/java/com/pmart/order/orchestration/application/RedeliveryPaymentService.java:77`

## D. order-service

카테고리: 7, 40; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/order-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `order_fulfillment_fact` | `V10__order_fulfillment_facts.sql:3` |
| `order_redelivery_destination` | `V12__redelivery_destination.sql:3` |
| `order_time_change` | `V13__reservation_time_change.sql:3` |
| `order_delivery` | `V18__order_delivery.sql:3` |
| `order_coupon_hold` | `V19__order_coupon_hold.sql:3` |
| `order_draft` | `V2__order_drafts.sql:3` |
| `customer_order` | `V4__orders.sql:3` |
| `customer_order_line` | `V4__orders.sql:41` |
| `customer_order_shipping` | `V5__order_shipping_snapshot.sql:5` |
| `order_fulfillment_issue` | `V7__fulfillment_issues.sql:2` |

### API 계약과 구현 후보

계약: `contracts/openapi/order-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/order-service/src/main/java/com/pmart/order/api/DraftsController.java`
- `C2`: `services/order-service/src/main/java/com/pmart/order/api/FulfillmentIssuesController.java`
- `C3`: `services/order-service/src/main/java/com/pmart/order/api/InternalController.java`
- `C4`: `services/order-service/src/main/java/com/pmart/order/api/OrderLookupsController.java`
- `C5`: `services/order-service/src/main/java/com/pmart/order/api/OrderMetricsController.java`
- `C6`: `services/order-service/src/main/java/com/pmart/order/api/OrdersController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /fulfillment-issues` | `listFulfillmentIssues / C2:24` |
| I | `POST /fulfillment-issues/{issueId}/acknowledgements` | `acknowledgeFulfillmentIssue / C2:33` |
| I | `GET /delivery-options` | `getDeliveryOptions / C1:97` |
| I | `POST /order-drafts` | `createOrderDraft / C1:62` |
| I | `GET /order-drafts/{draftId}` | `getOrderDraft / C1:91` |
| I | `POST /order-drafts/{draftId}/checkouts` | `startCheckout / C1:178` |
| I | `GET /orders` | `listOrders / C6:223` |
| I | `GET /orders/{orderId}` | `getOrder / C6:141` |
| I | `POST /orders/{orderId}/hides` | `hideOrder / C6:255` |
| I | `POST /orders/{orderId}/reservation-time-changes` | `requestReservationTimeChange / C6:91` |
| I | `GET /orders/{orderId}/reservation-time-changes/{requestId}` | `getReservationTimeChange / C6:122` |
| I | `GET /orders/lookups` | `searchOrdersForStaff / C4:42` |
| I | `GET /orders/lookups/{orderId}` | `getOrderForStaff / C4:77` |
| I | `POST /orders/lookups/{orderId}/pii-reveals` | `revealOrderPiiForStaff / C4:122` |
| I | `GET /orders/frequent-items` | `listFrequentItems / C6:65` |
| I | `GET /orders/metrics/customers` | `getCustomerPurchaseMetrics / C5:97` |
| I | `GET /orders/metrics/customer-summaries` | `getCustomerPurchaseSummaries / C5:35` |
| I | `GET /orders/metrics/customer-ids` | `findCustomersByLastOrder / C5:67` |
| I | `GET /orders/metrics/summary` | `getOrderMetricsSummary / C5:112` |
| I | `GET /orders/metrics/top-products` | `getTopProductMetrics / C5:134` |
| I | `GET /orders/metrics/series` | `getOrderMetricsSeries / C5:163` |
| I | `POST /internal/orders/{orderId}/confirmation` | `confirmOrder / C3:58` |
| I | `GET /internal/orders/{orderId}` | `getInternalOrder / C3:182` |
| I | `GET /internal/orders/{orderId}/delivery-destination` | `getOrderDeliveryDestination / C3:156` |
| I | `GET /internal/orders/{orderId}/drop-info` | `getOrderDropInfo / C3:126` |
| I | `POST /internal/orders/{orderId}/line-quantity-changes` | `applyLineQuantityChange / C3:81` |
| I | `GET /internal/accounts/{accountId}/withdrawal-eligibility` | `getWithdrawalEligibility / C3:241` |
| C | `GET /internal/order-lines/{orderLineId}/delivery-facts` | `getOrderLineDeliveryFacts` |
| C | `GET /internal/customer-commitments` | `listCustomerCommitments` |
| I | `POST /orders/lookups/{orderId}/redelivery-destinations` | `recordRedeliveryDestination / C4:145` |
| I | `GET /internal/orders/{orderId}/redelivery-destinations/{destinationId}` | `getRedeliveryDestination / C3:110` |
| I | `POST /internal/orders/{orderId}/reservation-time-changes/{requestId}/results` | `recordReservationTimeChangeResult / C3:265` |
| I | `GET /internal/orders/{orderId}/rider-summary` | `getRiderOrderSummary / C3:285` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ClaimClosed`: `services/order-service/src/main/java/com/pmart/order/infrastructure/ClaimEventConsumers.java:23`
- `DeliveryAssigned`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:23`
- `DeliveryCancelledBeforePickup`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:27`
- `DeliveryCompleted`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:25` (참조 2곳)
- `DeliveryCreated`: `services/order-service/src/main/java/com/pmart/order/application/DeliveryLinks.java:43` (참조 2곳)
- `DeliveryFailed`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:26`
- `DeliveryFailureReverted`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:33`
- `OrderCancelled`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:802`
- `OrderCompleted`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:656`
- `OrderConfirmed`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:1136`
- `OrderLineQuantityChanged`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:368` (참조 4곳)
- `OrderPartiallyDelivered`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:546`
- `OrderPreparationStarted`: `services/order-service/src/main/java/com/pmart/order/application/OrderService.java:404`
- `PackageHandedOver`: `services/order-service/src/main/java/com/pmart/order/infrastructure/FulfillmentEventConsumers.java:27`
- `PickupCompleted`: `services/order-service/src/main/java/com/pmart/order/domain/DeliveryLinkRules.java:24`
- `PreparationStarted`: `services/order-service/src/main/java/com/pmart/order/infrastructure/FulfillmentEventConsumers.java:25`
- `ReservationBlockCleared`: `services/order-service/src/main/java/com/pmart/order/infrastructure/FulfillmentEventConsumers.java:63`
- `ReservationBlocked`: `services/order-service/src/main/java/com/pmart/order/infrastructure/FulfillmentEventConsumers.java:61`
- `ReservationTimeChanged`: `services/order-service/src/main/java/com/pmart/order/application/TimeChangeService.java:228`

## D. payment-service

카테고리: 8; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/payment-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `payment_attempt` | `V2__payment_attempts.sql:5` |
| `payment_cancel` | `V2__payment_attempts.sql:53` |
| `payment_event_log` | `V2__payment_attempts.sql:84` |
| `payment_inquiry` | `V2__payment_attempts.sql:99` |
| `toss_webhook_event` | `V2__payment_attempts.sql:110` |

### API 계약과 구현 후보

계약: `contracts/openapi/payment-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/payment-service/src/main/java/com/pmart/payment/api/CancellationsController.java`
- `C2`: `services/payment-service/src/main/java/com/pmart/payment/api/CheckoutController.java`
- `C3`: `services/payment-service/src/main/java/com/pmart/payment/api/PaymentsController.java`
- `C4`: `services/payment-service/src/main/java/com/pmart/payment/api/WebhooksController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /internal/payments` | `startPayment / C3:43` |
| I | `GET /internal/payments/{paymentAttemptId}` | `getPayment / C3:80` |
| I | `POST /internal/payments/{paymentAttemptId}/inquiries` | `createPaymentInquiry / C3:89` |
| I | `GET /internal/payments/{paymentAttemptId}/inquiries/{requestId}` | `getPaymentInquiry / C3:101` |
| I | `POST /internal/payments/{paymentAttemptId}/cancellations` | `createCancellation / C1:25` |
| I | `POST /internal/payments/{paymentAttemptId}/compensation-cancellations` | `createCompensationCancellation / C1:46` |
| I | `GET /internal/payments/{paymentAttemptId}/cancellations/{requestId}` | `getCancellation / C1:64` |
| I | `POST /payment-confirmations` | `confirmPayment / C2:28` |
| I | `POST /payment-authorization-failures` | `reportAuthorizationFailure / C2:36` |
| I | `GET /payments/{orderId}` | `getCheckoutPayment / C2:47` |
| I | `GET /payment-widget-config` | `getPaymentWidgetConfig / C2:53` |
| I | `POST /webhooks/toss` | `receiveTossWebhook / C4:25` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `CompensationCancelResult`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:92`
- `PaymentApproved`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:44`
- `PaymentFailed`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:54`
- `PaymentMismatch`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:70`
- `PaymentResultUnknown`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:62`
- `RefundResult`: `services/payment-service/src/main/java/com/pmart/payment/application/PaymentEvents.java:107` (참조 2곳)

## D. pricing-service

카테고리: 3; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/pricing-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `sku_projection` | `V2__price_versions.sql:5` |
| `price_version` | `V2__price_versions.sql:18` |
| `price_approval` | `V2__price_versions.sql:40` |
| `price_approval_line` | `V2__price_versions.sql:50` |
| `price_version_application` | `V2__price_versions.sql:63` |
| `price_quote` | `V2__price_versions.sql:72` |
| `price_import_batch` | `V3__price_import_batch.sql:4` |
| `price_import_line` | `V3__price_import_batch.sql:24` |

### API 계약과 구현 후보

계약: `contracts/openapi/pricing-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/pricing-service/src/main/java/com/pmart/pricing/api/InternalController.java`
- `C2`: `services/pricing-service/src/main/java/com/pmart/pricing/api/PriceImportController.java`
- `C3`: `services/pricing-service/src/main/java/com/pmart/pricing/api/PriceVersionsController.java`
- `C4`: `services/pricing-service/src/main/java/com/pmart/pricing/api/PricesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /prices/{sku}` | `getPrice / C4:30` |
| I | `GET /prices` | `listPrices / C4:37` |
| I | `GET /price-versions/{sku}` | `listPriceVersions / C4:43` |
| I | `POST /price-version-applications` | `applyPriceVersion / C3:28` |
| I | `GET /price-version-applications/{requestId}` | `getPriceVersionApplication / C3:52` |
| I | `POST /price-import-batches` | `uploadPriceImportBatch / C2:34` |
| I | `GET /price-import-batches/{batchId}` | `getPriceImportBatch / C2:49` |
| I | `PUT /price-import-batches/{batchId}/lines/{seedProductId}` | `updatePriceImportLine / C2:55` |
| I | `POST /price-import-batches/{batchId}/refreshes` | `refreshPriceImportBatch / C2:74` |
| I | `POST /price-import-batches/{batchId}/submissions` | `submitPriceImportBatch / C2:81` |
| I | `POST /internal/quotes` | `createQuote / C1:27` |
| I | `GET /internal/quotes/{quoteId}` | `getQuote / C1:51` |
| I | `GET /internal/prices` | `listPricesInternal / C1:56` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/pricing-service/src/main/java/com/pmart/pricing/application/PriceApprovalApplier.java:212`
- `ApprovalDecided`: `services/pricing-service/src/main/java/com/pmart/pricing/application/PriceApprovalApplier.java:76`
- `PriceVersionEffective`: `services/pricing-service/src/main/java/com/pmart/pricing/application/PriceActivator.java:67`
- `ProductVersionPublished`: `services/pricing-service/src/main/java/com/pmart/pricing/application/SkuProjector.java:30`
- `SkuIssued`: `services/pricing-service/src/main/java/com/pmart/pricing/application/SkuProjector.java:27`

## D. procurement-service

카테고리: 19; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/procurement-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `POST /purchase-orders` | `createPurchaseOrder` |
| X | `GET /purchase-orders/{purchaseOrderId}` | `getPurchaseOrder` |
| X | `POST /purchase-orders/{purchaseOrderId}/cancellations` | `cancelPurchaseOrder` |
| X | `POST /internal/asn-receipts` | `receiveAsn` |
| X | `GET /internal/asn-receipts/{asnId}` | `getAsnReceipt` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. product-content-service

카테고리: 2, 36; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/product-content-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `product_projection` | `V2__content_registration.sql:6` |
| `product_source_ref` | `V2__content_registration.sql:19` |
| `content_draft` | `V2__content_registration.sql:28` |
| `content_image` | `V2__content_registration.sql:58` |
| `product_content` | `V2__content_registration.sql:82` |
| `content_import_batch` | `V2__content_registration.sql:101` |
| `content_import_batch_item` | `V2__content_registration.sql:120` |
| `approval_application` | `V2__content_registration.sql:131` |
| `review_rating` | `V3__review_rating.sql:3` |
| `content_image_variant` | `V4__image_variant_prepared.sql:3` |

### API 계약과 구현 후보

계약: `contracts/openapi/product-content-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/product-content-service/src/main/java/com/pmart/product/content/api/ContentImagesController.java`
- `C2`: `services/product-content-service/src/main/java/com/pmart/product/content/api/InternalController.java`
- `C3`: `services/product-content-service/src/main/java/com/pmart/product/content/api/ProductContentsController.java`
- `C4`: `services/product-content-service/src/main/java/com/pmart/product/content/api/RegistrationController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /product-contents/{productId}` | `getProductContent / C3:39` |
| I | `GET /product-contents` | `listProductContents / C3:46` |
| I | `GET /product-contents/{productId}/rating-summary` | `getRatingSummary / C3:31` |
| C | `POST /product-contents/{productId}/publications` | `publishProductContent` |
| C | `GET /product-contents/{productId}/publications/{requestId}` | `getPublication` |
| I | `POST /content-drafts` | `createContentDraft / C4:138` |
| I | `GET /content-drafts` | `listContentDrafts / C4:97` |
| I | `GET /content-drafts/counts` | `countContentDrafts / C4:127` |
| I | `GET /content-drafts/image-specs` | `getContentImageSpecs / C4:47` |
| I | `GET /content-drafts/{draftId}` | `getContentDraft / C4:145` |
| I | `PUT /content-drafts/{draftId}` | `updateContentDraft / C4:151` |
| I | `POST /content-drafts/{draftId}/images` | `uploadContentImage / C4:170` |
| I | `POST /content-drafts/{draftId}/submissions` | `submitContentDraft / C4:191` |
| I | `POST /content-import-batches` | `uploadContentImportBatch / C4:198` |
| I | `GET /content-import-batches/{batchId}` | `getContentImportBatch / C4:213` |
| I | `POST /content-import-batches/{batchId}/submissions` | `submitContentImportBatch / C4:219` |
| I | `GET /content-images/{imageId}` | `getContentImage / C1:33` |
| I | `GET /internal/product-contents/{productId}/snapshot` | `getContentSnapshotInternal / C2:25` |
| I | `GET /internal/product-contents/{productId}/projection-status` | `getProjectionStatusInternal / C2:32` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ApprovalReceipts.java:85`
- `ApprovalDecided`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ContentApprovalApplier.java:69`
- `ProductContentPublished`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ContentApprovalApplier.java:206`
- `ProductVersionPublished`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ProductProjectionApplier.java:41` (참조 2곳)
- `ReviewDeleted`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ReviewRatingProjector.java:29` (참조 2곳)
- `ReviewPublished`: `services/product-content-service/src/main/java/com/pmart/product/content/application/ReviewRatingProjector.java:30` (참조 2곳)

## D. product-service

카테고리: 1; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/product-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `category_tree_version` | `V2__product_registration.sql:5` |
| `category_node` | `V2__product_registration.sql:19` |
| `filter_group` | `V2__product_registration.sql:35` |
| `filter_option` | `V2__product_registration.sql:45` |
| `category_filter` | `V2__product_registration.sql:54` |
| `base_product` | `V2__product_registration.sql:65` |
| `product` | `V2__product_registration.sql:74` |
| `product_category` | `V2__product_registration.sql:90` |
| `product_filter_option` | `V2__product_registration.sql:100` |
| `sku` | `V2__product_registration.sql:111` |
| `sku_barcode` | `V2__product_registration.sql:137` |
| `sku_logistics_spec` | `V2__product_registration.sql:153` |
| `product_version` | `V2__product_registration.sql:167` |
| `product_import_batch` | `V2__product_registration.sql:178` |
| `product_draft` | `V2__product_registration.sql:192` |
| `product_source_link` | `V2__product_registration.sql:219` |
| `approval_application` | `V2__product_registration.sql:231` |
| `sale_state_grant` | `V3__sale_state_and_sku_issuance.sql:6` |
| `sale_state_change` | `V3__sale_state_and_sku_issuance.sql:17` |
| `sku_issuance_request` | `V3__sale_state_and_sku_issuance.sql:31` |

### API 계약과 구현 후보

계약: `contracts/openapi/product-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/product-service/src/main/java/com/pmart/product/api/BarcodesController.java`
- `C2`: `services/product-service/src/main/java/com/pmart/product/api/CategoriesController.java`
- `C3`: `services/product-service/src/main/java/com/pmart/product/api/CommandsController.java`
- `C4`: `services/product-service/src/main/java/com/pmart/product/api/InternalController.java`
- `C5`: `services/product-service/src/main/java/com/pmart/product/api/ProductsController.java`
- `C6`: `services/product-service/src/main/java/com/pmart/product/api/RegistrationController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /products` | `listProducts / C5:47` |
| I | `GET /products/{productId}` | `getProduct / C5:35` |
| I | `POST /products/{productId}/sale-state-changes` | `changeSaleState / C3:32` |
| I | `GET /products/{productId}/sale-state-changes/{requestId}` | `getSaleStateChange / C3:54` |
| I | `GET /skus/{sku}` | `getSku / C5:41` |
| I | `POST /sku-issuances` | `issueSku / C3:61` |
| I | `GET /sku-issuances/{requestId}` | `getSkuIssuance / C3:81` |
| I | `GET /categories/tree` | `getCategoryTree / C2:28` |
| I | `GET /categories/{categoryId}/filters` | `getCategoryFilters / C2:54` |
| I | `POST /category-tree-versions` | `createCategoryTreeVersion / C6:56` |
| I | `POST /category-tree-additions` | `createCategoryTreeAddition / C6:101` |
| I | `POST /category-tree-addition-uploads` | `uploadCategoryTreeAddition / C6:89` |
| I | `GET /category-tree-versions/{version}` | `getCategoryTreeVersion / C6:138` |
| I | `POST /product-drafts` | `createProductDraft / C6:144` |
| I | `GET /product-drafts/{draftId}` | `getProductDraft / C6:159` |
| I | `PUT /product-drafts/{draftId}` | `updateProductDraft / C6:165` |
| I | `POST /product-drafts/{draftId}/submissions` | `submitProductDraft / C6:184` |
| I | `POST /products/{productId}/edit-drafts` | `createProductEditDraft / C6:152` |
| I | `POST /product-import-batches` | `uploadProductImportBatch / C6:191` |
| I | `GET /product-import-batches/{batchId}` | `getProductImportBatch / C6:206` |
| I | `POST /product-import-batches/{batchId}/submissions` | `submitProductImportBatch / C6:212` |
| I | `GET /product-import-batches/{batchId}/id-map` | `getProductImportIdMap / C6:219` |
| I | `GET /barcodes/{barcode}` | `resolveBarcode / C1:23` |
| I | `GET /internal/skus/{sku}` | `getSkuInternal / C4:39` |
| I | `GET /internal/skus` | `listSkusInternal / C4:44` |
| I | `POST /internal/source-link-lookups` | `lookupSourceLinks / C4:61` |
| I | `POST /internal/purchase-limit-checks` | `checkPurchaseLimit / C4:75` |
| I | `GET /internal/products/{productId}/versions/{version}` | `getProductVersionInternal / C4:70` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/product-service/src/main/java/com/pmart/product/application/ApprovalReceipts.java:85`
- `ApprovalDecided`: `services/product-service/src/main/java/com/pmart/product/application/ApprovalApplier.java:84`
- `CategoryChanged`: `services/product-service/src/main/java/com/pmart/product/application/CategoryTreeService.java:322`
- `ProductSaleStateChanged`: `services/product-service/src/main/java/com/pmart/product/application/SaleStateService.java:126`
- `ProductVersionPublished`: `services/product-service/src/main/java/com/pmart/product/application/ApprovalApplier.java:378`
- `SkuIssued`: `services/product-service/src/main/java/com/pmart/product/application/ApprovalApplier.java:358`

## D. promotion-service

카테고리: 3; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/promotion-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `promotion` | `V2__promotions.sql:4` |
| `promotion_target` | `V2__promotions.sql:41` |
| `sku_category` | `V2__promotions.sql:50` |
| `sku_product` | `V2__promotions.sql:56` |
| `coupon` | `V2__promotions.sql:64` |
| `coupon_hold` | `V2__promotions.sql:85` |
| `sku_price` | `V3__display_discounts.sql:4` |
| `sku_display_discount` | `V3__display_discounts.sql:13` |
| `signup_grant` | `V4__signup_and_compensation_coupons.sql:5` |
| `compensation_grant` | `V4__signup_and_compensation_coupons.sql:13` |
| `theme_copy` | `V5__theme_targets_and_recipients.sql:5` |
| `theme_copy_product` | `V5__theme_targets_and_recipients.sql:11` |
| `theme_copy_state` | `V5__theme_targets_and_recipients.sql:18` |
| `promotion_recipient` | `V5__theme_targets_and_recipients.sql:29` |

### API 계약과 구현 후보

계약: `contracts/openapi/promotion-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/promotion-service/src/main/java/com/pmart/promotion/api/CouponRecordsController.java`
- `C2`: `services/promotion-service/src/main/java/com/pmart/promotion/api/CouponsController.java`
- `C3`: `services/promotion-service/src/main/java/com/pmart/promotion/api/InternalController.java`
- `C4`: `services/promotion-service/src/main/java/com/pmart/promotion/api/PromotionsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /promotions` | `createPromotion / C4:40` |
| I | `GET /promotions` | `listPromotions / C4:106` |
| I | `GET /promotions/{promotionId}` | `getPromotion / C4:101` |
| I | `PUT /promotions/{promotionId}` | `updatePromotion / C4:53` |
| I | `POST /promotions/{promotionId}/submissions` | `submitPromotion / C4:127` |
| I | `POST /promotions/{promotionId}/end-submissions` | `submitPromotionEnd / C4:134` |
| I | `POST /promotions/{promotionId}/coupon-grants` | `grantCoupons / C4:145` |
| I | `GET /promotions/theme-targets` | `listPromotionThemeTargets / C4:74` |
| I | `GET /promotions/coupons` | `listCouponRecords / C1:29` |
| I | `GET /promotions/quantity-offer-items` | `listQuantityOfferItems / C2:24` |
| I | `GET /coupon-campaigns` | `listCouponCampaigns / C2:41` |
| I | `POST /coupon-campaigns/{promotionId}/downloads` | `downloadCoupon / C2:50` |
| I | `GET /me/coupons` | `listMyCoupons / C2:58` |
| I | `POST /internal/price-discounts` | `lookupPriceDiscounts / C3:51` |
| I | `GET /internal/quantity-offers` | `lookupQuantityOffers / C3:31` |
| I | `POST /internal/coupon-quotes` | `quoteCoupon / C3:83` |
| I | `POST /internal/coupon-holds` | `holdCoupon / C3:101` |
| I | `GET /internal/coupon-holds/{holdId}` | `getCouponHold / C3:117` |
| I | `POST /internal/coupon-holds/{holdId}/confirmations` | `confirmCouponHold / C3:122` |
| I | `POST /internal/coupon-holds/{holdId}/releases` | `releaseCouponHold / C3:128` |
| I | `POST /internal/coupon-holds/{holdId}/restorations` | `restoreCouponHold / C3:134` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/promotion-service/src/main/java/com/pmart/promotion/application/PromotionApprovals.java:161`
- `ApprovalDecided`: `services/promotion-service/src/main/java/com/pmart/promotion/application/PromotionApprovals.java:52`
- `CouponIssued`: `services/promotion-service/src/main/java/com/pmart/promotion/application/CouponService.java:244`
- `CustomerIdentityVerified`: `services/promotion-service/src/main/java/com/pmart/promotion/application/SignupCoupons.java:61`
- `OrderCancelled`: `services/promotion-service/src/main/java/com/pmart/promotion/application/CompensationCoupons.java:55`
- `PriceVersionEffective`: `services/promotion-service/src/main/java/com/pmart/promotion/application/PriceProjection.java:25`
- `ProductVersionPublished`: `services/promotion-service/src/main/java/com/pmart/promotion/application/ProductProjection.java:25`
- `SkuDisplayDiscountChanged`: `services/promotion-service/src/main/java/com/pmart/promotion/application/DisplayDiscountSync.java:168`

## D. rag-query-service

카테고리: 37; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/rag-query-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/rag-query-service/src/main/java/com/pmart/ragquery/api/RagSearchController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /rag-searches` | `ragSearchForUser / C1:38` |
| I | `POST /internal/rag-searches` | `ragSearch / C1:69` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. replenishment-service

카테고리: 18; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/replenishment-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `GET /replenishment-status` | `getReplenishmentStatus` |
| X | `POST /plan-runs` | `createPlanRun` |
| X | `GET /plan-runs/{planRunId}` | `getPlanRun` |
| X | `GET /recommendations` | `listRecommendations` |
| X | `GET /supply-requests/{supplyRequestId}` | `getSupplyRequest` |
| X | `GET /allocation-candidates` | `listAllocationCandidates` |
| X | `GET /transfers/{trfId}` | `getTransfer` |
| X | `POST /transfers/{trfId}/changes` | `requestTransferChange` |
| X | `POST /transfers/{trfId}/cancellations` | `requestTransferCancellation` |
| X | `POST /transfers/{trfId}/residual-closures` | `closeTransferResidual` |
| X | `GET /transfers/{trfId}/requests/{requestId}` | `getTransferRequest` |
| X | `GET /policies` | `getPolicies` |
| X | `POST /internal/supply-requests` | `receiveSupplyRequest` |
| X | `POST /internal/transfer-approvals` | `applyTransferApproval` |
| X | `GET /internal/supply-status` | `getSupplyStatus` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. review-service

카테고리: 10, 36; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/review-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `review_eligibility` | `V2__reviews.sql:3` |
| `review` | `V2__reviews.sql:3` |
| `review_photo` | `V2__reviews.sql:40` |
| `review_helpful` | `V5__review_helpful.sql:4` |
| `review_report` | `V6__review_report.sql:3` |

### API 계약과 구현 후보

계약: `contracts/openapi/review-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/review-service/src/main/java/com/pmart/review/api/EligibilitiesController.java`
- `C2`: `services/review-service/src/main/java/com/pmart/review/api/InternalController.java`
- `C3`: `services/review-service/src/main/java/com/pmart/review/api/PhotosController.java`
- `C4`: `services/review-service/src/main/java/com/pmart/review/api/ReviewReportsController.java`
- `C5`: `services/review-service/src/main/java/com/pmart/review/api/ReviewsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /me/review-eligibilities` | `listMyReviewEligibilities / C1:22` |
| I | `POST /reviews` | `createReview / C5:34` |
| I | `GET /reviews/{reviewId}` | `getReview / C5:114` |
| I | `PATCH /reviews/{reviewId}` | `updateReview / C5:49` |
| I | `DELETE /reviews/{reviewId}` | `deleteReview / C5:66` |
| I | `PUT /reviews/{reviewId}/helpful` | `markReviewHelpful / C5:73` |
| I | `DELETE /reviews/{reviewId}/helpful` | `unmarkReviewHelpful / C5:80` |
| I | `POST /reviews/{reviewId}/reports` | `reportReview / C5:96` |
| I | `GET /review-reports` | `listReviewReports / C4:33` |
| I | `GET /review-reports/{reviewId}` | `getReviewReportDetail / C4:43` |
| I | `POST /review-reports/{reviewId}/resolutions` | `resolveReviewReports / C4:87` |
| I | `GET /products/{productId}/reviews` | `listProductReviews / C5:119` |
| I | `POST /review-photos` | `uploadReviewPhoto / C3:30` |
| I | `GET /review-photos/{photoId}` | `getReviewPhoto / C3:43` |
| I | `GET /internal/reviews/{reviewId}` | `getReviewInternal / C2:21` |
| I | `GET /internal/orders/{orderId}/review-status` | `getOrderReviewStatus / C2:26` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `DeliveryCompleted`: `services/review-service/src/main/java/com/pmart/review/infrastructure/ReviewEventConsumers.java:20`
- `ReviewDeleted`: `services/review-service/src/main/java/com/pmart/review/application/ReviewReports.java:189` (참조 2곳)
- `ReviewPublished`: `services/review-service/src/main/java/com/pmart/review/application/ReviewService.java:677`

## D. rider-auth-service

카테고리: 29; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/rider-auth-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `rider_account` | `V1__rider_auth.sql:6` |
| `rider_identity` | `V1__rider_auth.sql:16` |
| `rider_auth_request` | `V1__rider_auth.sql:28` |
| `rider_auth_restriction` | `V1__rider_auth.sql:46` |
| `rider_session` | `V1__rider_auth.sql:53` |
| `rider_refresh_token` | `V1__rider_auth.sql:70` |
| `rider_session_cut` | `V2__rider_session_cut.sql:4` |
| `naver_email_hold` | `V4__naver_email_hold.sql:4` |

### API 계약과 구현 후보

계약: `contracts/openapi/rider-auth-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/api/InternalController.java`
- `C2`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/api/KeysController.java`
- `C3`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/api/LoginsController.java`
- `C4`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/api/TokensController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /rider-auth/naver-token-exchanges` | `exchangeNaverCode / C3:27` |
| I | `POST /rider-auth/social-logins` | `riderSocialLogin / C3:44` |
| I | `GET /rider-auth/social-logins/{authRequestId}` | `getRiderSocialLogin / C3:59` |
| I | `POST /rider-auth/tokens` | `refreshRiderTokens / C4:28` |
| I | `POST /rider-auth/logouts` | `riderLogout / C4:39` |
| I | `GET /rider-auth/sessions/current` | `getCurrentRiderSession / C4:46` |
| I | `GET /internal/riders/{riderId}/identity` | `getRiderIdentityInternal / C1:23` |
| I | `GET /internal/jwks` | `getRiderJwks / C2:24` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `RiderAuthenticated`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/application/RiderLoginService.java:137`
- `RiderRestricted`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/application/RiderSessionCuts.java:39`
- `RiderWithdrawn`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/application/RiderWithdrawals.java:30`
- `SubjectBlocked`: `services/rider-auth-service/src/main/java/com/pmart/riderauth/application/SessionBlocks.java:42`

## D. rider-service

카테고리: 24; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/rider-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `rider_appeal` | `V11__rider_appeal.sql:2` |
| `rider_phone_verification` | `V12__phone_verification_rejoin.sql:3` |
| `rider_rejoin_block` | `V12__phone_verification_rejoin.sql:17` |
| `rider_withdrawal_hold` | `V13__withdrawal_hold.sql:3` |
| `rider_provider_profile` | `V15__rider_provider_profile.sql:4` |
| `rider` | `V2__riders.sql:4` |
| `rider_delivery_area` | `V2__riders.sql:37` |
| `rider_consent` | `V2__riders.sql:46` |
| `rider_restriction_history` | `V3__restriction_history.sql:4` |
| `rider_complaint` | `V4__complaint_reviews.sql:4` |
| `rider_restriction_review` | `V4__complaint_reviews.sql:18` |
| `rider_withdrawal` | `V7__withdrawal.sql:8` |
| `rider_duty_segment` | `V9__duty_segments.sql:8` |

### API 계약과 구현 후보

계약: `contracts/openapi/rider-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/rider-service/src/main/java/com/pmart/rider/api/AppealsController.java`
- `C2`: `services/rider-service/src/main/java/com/pmart/rider/api/InternalController.java`
- `C3`: `services/rider-service/src/main/java/com/pmart/rider/api/MeController.java`
- `C4`: `services/rider-service/src/main/java/com/pmart/rider/api/OperatorController.java`
- `C5`: `services/rider-service/src/main/java/com/pmart/rider/api/PhoneVerificationsController.java`
- `C6`: `services/rider-service/src/main/java/com/pmart/rider/api/SignupController.java`
- `C7`: `services/rider-service/src/main/java/com/pmart/rider/api/StaffActionsController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `POST /riders/signups` | `createRiderSignup / C6:71` |
| I | `POST /riders/license-checks` | `checkRiderLicense / C6:64` |
| I | `POST /riders/phone-checks` | `checkRiderPhone / C6:28` |
| I | `POST /riders/account-checks` | `checkRiderAccount / C6:37` |
| I | `GET /riders/bank-codes` | `listBankCodes / C6:47` |
| I | `GET /riders/signups/{requestId}` | `getRiderSignup / C6:114` |
| I | `POST /riders/me/phone-verifications` | `startRiderPhoneVerification / C5:43` |
| I | `GET /riders/me/phone-verifications/{verificationId}` | `getRiderPhoneVerification / C5:57` |
| I | `POST /riders/me/phone-verifications/{verificationId}/confirmations` | `confirmRiderPhoneVerification / C5:62` |
| I | `GET /riders/me` | `getMyRider / C3:57` |
| I | `PATCH /riders/me` | `updateMyRider / C3:112` |
| I | `GET /riders/me/provider-profile` | `getMyProviderProfile / C3:79` |
| I | `GET /riders/me/profile-image` | `getMyRiderProfileImage / C3:30` |
| I | `GET /riders/me/location-area` | `getMyLocationArea / C3:98` |
| I | `PUT /riders/me/state` | `setMyOperatingState / C3:156` |
| I | `GET /riders/me/state` | `getMyOperatingState / C3:148` |
| I | `PUT /riders/me/settings` | `setMyDispatchSettings / C3:179` |
| I | `GET /riders/me/settings` | `getMyDispatchSettings / C3:174` |
| I | `POST /riders/me/withdrawals` | `createMyWithdrawal / C3:198` |
| I | `GET /riders/me/withdrawals/{requestId}` | `getMyWithdrawal / C3:225` |
| I | `GET /riders` | `searchRidersForStaff / C4:61` |
| I | `GET /riders/display-names` | `getRiderDisplayNames / C4:108` |
| I | `GET /riders/{riderId}` | `getRiderForStaff / C4:132` |
| I | `POST /riders/{riderId}/pii-reveals` | `revealRiderPiiForStaff / C4:197` |
| I | `POST /riders/{riderId}/duty-ends` | `endRiderDutyForStaff / C4:307` |
| I | `POST /riders/{riderId}/restrictions` | `changeRiderRestriction / C4:284` |
| I | `GET /riders/{riderId}/restrictions` | `listRiderRestrictions / C4:320` |
| I | `GET /riders/restriction-reviews` | `listRiderRestrictionReviews / C4:370` |
| I | `POST /riders/restriction-reviews/{reviewId}/decisions` | `decideRiderRestrictionReview / C4:381` |
| I | `GET /rider-staff-actions` | `listRiderStaffActions / C7:24` |
| I | `POST /riders/me/appeals` | `submitRiderAppeal / C1:25` |
| I | `GET /riders/me/appeals` | `listMyRiderAppeals / C1:37` |
| I | `GET /rider-appeals` | `listRiderAppeals / C1:44` |
| I | `POST /rider-appeals/{appealId}/decisions` | `decideRiderAppeal / C1:55` |
| I | `GET /internal/rider-appeals/{appealId}` | `getRiderAppealInternal / C1:63` |
| I | `GET /internal/riders/eligible` | `listEligibleRiders / C2:33` |
| I | `GET /riders/withdrawals` | `listRiderWithdrawalsForStaff / C4:331` |
| I | `GET /riders/stats` | `getRiderStatsForStaff / C4:248` |
| I | `GET /internal/riders/on-duty` | `listOnDutyRidersInternal / C2:62` |
| I | `GET /internal/riders/recipients` | `listRiderRecipientsInternal / C2:83` |
| I | `GET /internal/riders/{riderId}/duty-segments` | `listRiderDutySegmentsInternal / C2:100` |
| I | `GET /internal/riders/{riderId}` | `getRiderInternal / C2:117` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `RiderAppealDecided`: `services/rider-service/src/main/java/com/pmart/rider/application/AppealService.java:242`
- `RiderAuthenticated`: `services/rider-service/src/main/java/com/pmart/rider/application/ProviderProfiles.java:23`
- `RiderComplaintRecorded`: `services/rider-service/src/main/java/com/pmart/rider/application/ComplaintService.java:39`
- `RiderHelpProfanityDetected`: `services/rider-service/src/main/java/com/pmart/rider/application/ProfanitySuspensions.java:38`
- `RiderProfanityDetected`: `services/rider-service/src/main/java/com/pmart/rider/application/ProfanitySuspensions.java:35`
- `RiderRestricted`: `services/rider-service/src/main/java/com/pmart/rider/application/ProfanitySuspensions.java:115` (참조 2곳)
- `RiderStateChanged`: `services/rider-service/src/main/java/com/pmart/rider/application/RiderService.java:518` (참조 2곳)
- `RiderWithdrawn`: `services/rider-service/src/main/java/com/pmart/rider/application/WithdrawalService.java:147`

## D. search-service

카테고리: 4, 37; 모듈: 있음.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/search-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/search-service/src/main/java/com/pmart/search/api/InternalController.java`
- `C2`: `services/search-service/src/main/java/com/pmart/search/api/RecentSearchesController.java`
- `C3`: `services/search-service/src/main/java/com/pmart/search/api/SearchController.java`
- `C4`: `services/search-service/src/main/java/com/pmart/search/api/SynonymRulesController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /search/products` | `searchProducts / C3:71` |
| I | `GET /search/suggestions` | `getSearchSuggestions / C3:183` |
| I | `GET /search/zero-result-keywords` | `listZeroResultKeywords / C3:305` |
| I | `GET /search/synonym-rules` | `getSynonymRules / C4:27` |
| I | `GET /search/synonym-rule-applications` | `listSynonymRuleApplications / C4:42` |
| I | `GET /search/category-images` | `getCategoryImages / C3:166` |
| I | `GET /search/filters` | `getSearchFilters / C3:197` |
| I | `GET /me/recent-searches` | `listRecentSearches / C2:26` |
| I | `DELETE /me/recent-searches` | `clearRecentSearches / C2:39` |
| I | `DELETE /me/recent-searches/{keyword}` | `deleteRecentSearch / C2:45` |
| 501 | `POST /internal/reindex-requests` | `requestReindex` |
| 501 | `GET /internal/reindex-requests/{requestId}` | `getReindexRequest` |
| I | `GET /internal/index-status` | `getIndexStatus / C1:29` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/search-service/src/main/java/com/pmart/search/infrastructure/ApprovalReceiptSender.java:50`
- `ApprovalDecided`: `services/search-service/src/main/java/com/pmart/search/application/SynonymRegistry.java:97`
- `PriceVersionEffective`: `services/search-service/src/main/java/com/pmart/search/application/IndexStatus.java:65`
- `ProductContentPublished`: `services/search-service/src/main/java/com/pmart/search/application/IndexStatus.java:63`
- `ProductSaleStateChanged`: `services/search-service/src/main/java/com/pmart/search/application/IndexStatus.java:64`

## D. storefront-service

카테고리: 4, 40; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/storefront-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `display_sku_discount` | `V10__display_sku_discount.sql:3` |
| `display_product` | `V2__display_projection.sql:4` |
| `display_sku_price` | `V2__display_projection.sql:19` |
| `sku_handling` | `V4__sku_handling.sql:4` |
| `review_rating` | `V6__review_rating.sql:3` |
| `sku_sales_line` | `V7__ranking_signals.sql:4` |
| `product_ranking_signal` | `V7__ranking_signals.sql:17` |
| `layout_draft` | `V9__layout_drafts_versions.sql:3` |
| `layout_version` | `V9__layout_drafts_versions.sql:21` |
| `banner_image` | `V9__layout_drafts_versions.sql:32` |

### API 계약과 구현 후보

계약: `contracts/openapi/storefront-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/storefront-service/src/main/java/com/pmart/storefront/api/InternalController.java`
- `C2`: `services/storefront-service/src/main/java/com/pmart/storefront/api/LayoutsController.java`
- `C3`: `services/storefront-service/src/main/java/com/pmart/storefront/api/StorefrontController.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /storefront/home` | `getHome / C3:63` |
| I | `GET /storefront/custom-tabs/{tabKey}` | `getCustomTab / C3:69` |
| I | `GET /storefront/tabs/{tabKey}` | `getTab / C3:98` |
| I | `GET /storefront/sections/{sectionId}/items` | `listSectionItems / C3:103` |
| I | `GET /storefront/care-cards` | `listCareCards / C3:397` |
| I | `GET /storefront/products/{productId}/related` | `listRelatedProducts / C3:427` |
| I | `GET /storefront/banners` | `listBanners / C3:152` |
| I | `POST /storefront/layout-drafts` | `createLayoutDraft / C2:74` |
| I | `GET /storefront/layout-drafts` | `listLayoutDrafts / C2:83` |
| I | `GET /storefront/layout-drafts/{draftId}` | `getLayoutDraft / C2:91` |
| I | `PUT /storefront/layout-drafts/{draftId}` | `updateLayoutDraft / C2:96` |
| I | `POST /storefront/layout-drafts/{draftId}/submissions` | `submitLayoutDraft / C2:109` |
| I | `GET /storefront/banner-image-specs` | `listBannerImageSpecs / C2:39` |
| I | `POST /storefront/banner-images` | `uploadBannerImage / C2:120` |
| I | `GET /storefront/banner-images/{imageId}` | `getBannerImage / C3:173` |
| C | `POST /storefront/layout-publications` | `publishLayout` |
| C | `GET /storefront/layout-publications/{requestId}` | `getLayoutPublication` |
| I | `POST /internal/storefront/ranking-signal-republications` | `republishRankingSignals / C1:33` |
| I | `GET /internal/storefront/themes` | `listPublishedThemesInternal / C1:41` |
| C | `GET /internal/storefront/layout-versions/current` | `getCurrentLayoutVersionInternal` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `ApplicationReceiptRecorded`: `services/storefront-service/src/main/java/com/pmart/storefront/application/LayoutPublisher.java:144`
- `ApprovalDecided`: `services/storefront-service/src/main/java/com/pmart/storefront/application/LayoutPublisher.java:61`
- `OrderConfirmed`: `services/storefront-service/src/main/java/com/pmart/storefront/application/RankingSignals.java:58` (참조 2곳)
- `OrderLineQuantityChanged`: `services/storefront-service/src/main/java/com/pmart/storefront/application/RankingSignals.java:70` (참조 2곳)
- `PriceVersionEffective`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:122`
- `ProductContentPublished`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:100`
- `ProductRankingSignalsChanged`: `services/storefront-service/src/main/java/com/pmart/storefront/application/RankingSignals.java:161`
- `ProductSaleStateChanged`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:115`
- `ProductVersionPublished`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:86`
- `ReviewDeleted`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:148` (참조 2곳)
- `ReviewPublished`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:149` (참조 2곳)
- `SkuDisplayDiscountChanged`: `services/storefront-service/src/main/java/com/pmart/storefront/infrastructure/CatalogEventConsumers.java:40`
- `SkuHandlingChanged`: `services/storefront-service/src/main/java/com/pmart/storefront/application/DisplayProjector.java:41`

## D. supplier-service

카테고리: 19; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/supplier-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `GET /suppliers` | `listSuppliers` |
| X | `POST /suppliers` | `registerSupplier` |
| X | `GET /suppliers/{supplierId}` | `getSupplier` |
| X | `POST /suppliers/{supplierId}/contracts` | `createSupplierContract` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. transport-execution-service

카테고리: 21; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/transport-execution-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `trip` | `V2__trip.sql:4` |
| `trip_stop` | `V2__trip.sql:41` |
| `trip_transfer` | `V2__trip.sql:57` |
| `trip_event` | `V2__trip.sql:68` |
| `handover` | `V2__trip.sql:83` |
| `trip_incident` | `V2__trip.sql:101` |

### API 계약과 구현 후보

계약: `contracts/openapi/transport-execution-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/transport-execution-service/src/main/java/com/pmart/transport/execution/api/ExecutionControllers.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /cdcs/{cdcId}/trips` | `listCenterTrips / C1:122` |
| I | `GET /mfcs/{mfcId}/inbound-trips` | `listMfcInboundTrips / C1:142` |
| I | `GET /trips/{tripId}` | `getTrip / C1:155` |
| I | `POST /trips/{tripId}/check-ins` | `checkInTrip / C1:160` |
| I | `POST /trips/{tripId}/loading-completions` | `completeLoading / C1:166` |
| I | `POST /trips/{tripId}/departures` | `departTrip / C1:172` |
| I | `POST /trips/{tripId}/physical-ends` | `endTrip / C1:178` |
| I | `POST /trips/{tripId}/stops/{stopSeq}/arrivals` | `arriveAtStop / C1:193` |
| I | `POST /trips/{tripId}/stops/{stopSeq}/handovers` | `recordHandover / C1:203` |
| I | `POST /trips/{tripId}/stops/{stopSeq}/departures` | `departStop / C1:213` |
| I | `POST /trips/{tripId}/incidents` | `raiseIncident / C1:232` |
| I | `POST /trips/{tripId}/incidents/{incidentId}/resolutions` | `resolveIncident / C1:245` |
| I | `POST /internal/trips` | `createTrip / C1:272` |
| I | `POST /internal/trips/{tripId}/cancellations` | `cancelTrip / C1:311` |
| I | `POST /internal/trips/{tripId}/commands/{command}` | `runTripCommand / C1:322` |
| I | `GET /internal/departures/{departureId}` | `getDepartureFact / C1:317` |

### 이벤트 구현 참조

계약 prefix: `contracts/events/`, suffix `.v1.json`. 각 사건의 첫 코드 참조를 함께 적었다(발행/소비 단정 아님).

- `StopArrived`: `services/transport-execution-service/src/main/java/com/pmart/transport/execution/application/TripService.java:1292`

## D. transport-planning-service

카테고리: 21; 모듈: 있음.

### 테이블 정의

정의 경로 prefix: `services/transport-planning-service/src/main/resources/db/migration/`

| 테이블 | 생성 DDL / 변경 |
|---|---|
| `route` | `V2__planning.sql:4` |
| `route_stop` | `V2__planning.sql:16` |
| `route_vehicle` | `V2__planning.sql:26` |
| `transport_request` | `V2__planning.sql:40` |
| `transport_order` | `V2__planning.sql:68` |
| `transport_order_stop` | `V2__planning.sql:97` |
| `transport_order_history` | `V2__planning.sql:107` |

### API 계약과 구현 후보

계약: `contracts/openapi/transport-planning-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

구현 파일 약칭:
- `C1`: `services/transport-planning-service/src/main/java/com/pmart/transport/planning/api/PlanningControllers.java`

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| I | `GET /cdcs/{cdcId}/routes` | `listRoutes / C1:50` |
| I | `POST /cdcs/{cdcId}/routes` | `createRoute / C1:64` |
| I | `GET /cdcs/{cdcId}/routes/{routeId}` | `getRoute / C1:59` |
| I | `POST /cdcs/{cdcId}/routes/{routeId}/regular-vehicles` | `setRegularVehicle / C1:80` |
| I | `GET /cdcs/{cdcId}/transport-requests` | `listTransportRequests / C1:108` |
| I | `GET /cdcs/{cdcId}/transport-requests/{trfId}` | `getTransportRequest / C1:132` |
| I | `POST /cdcs/{cdcId}/transport-requests/{trfId}/carryovers` | `carryOverTransportRequest / C1:137` |
| I | `POST /cdcs/{cdcId}/transport-orders/generations` | `generateTransportOrders / C1:159` |
| I | `GET /cdcs/{cdcId}/transport-orders` | `listTransportOrders / C1:183` |
| I | `POST /cdcs/{cdcId}/transport-orders/spot-orders` | `createSpotTransportOrder / C1:207` |
| I | `GET /cdcs/{cdcId}/transport-orders/{orderId}` | `getTransportOrder / C1:225` |
| I | `POST /cdcs/{cdcId}/transport-orders/{orderId}/request-moves` | `moveTransportRequest / C1:230` |
| I | `POST /cdcs/{cdcId}/transport-orders/{orderId}/confirmations` | `confirmTransportOrder / C1:250` |
| I | `POST /cdcs/{cdcId}/transport-orders/{orderId}/skips` | `skipTransportOrder / C1:269` |
| I | `POST /cdcs/{cdcId}/transport-orders/{orderId}/cancellations` | `cancelTransportOrder / C1:280` |
| I | `POST /internal/transport-orders/{orderId}/trip-updates` | `recordTripUpdate / C1:300` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

## D. transport-routing-service

카테고리: 21; 모듈: 없음 또는 별도 도구.

### 테이블 정의

서비스 자체 CREATE TABLE 정의 없음. 공통 표·외부 저장소·미구현은 본문과 구분한다.

### API 계약과 구현 후보

계약: `contracts/openapi/transport-routing-service.yaml`. 일반 prefix `/api/v1`; actuator 등 별도 경로는 해당 서버 설정 기준.

| 상태 | 메서드 / 경로 | operationId / 구현 위치 |
|---|---|---|
| X | `GET /internal/road-matrix` | `getRoadMatrix` |
| X | `POST /internal/route-candidates` | `computeRouteCandidates` |
| X | `GET /internal/route-candidates/{routingResultId}` | `getRouteCandidateResult` |

### 이벤트 구현 참조

수집한 계약명 문자열 참조 없음. HTTP·다른 언어·동적 이름까지 없다는 판정은 아님.

# 부록 E. 전달·검증 상태

- v3에는 단계 D의 D0~D9를 통합했다. 기존 DB 유지, 증분 선확보, 소유 서비스 스냅샷, 버전 인덱스 백필, 체크포인트, 변경/삭제 수렴, 선택적 임베딩, 집합·권한 검증, alias 전환·롤백과 실행 보고를 포함한다.
- v2의 부록 A~D(41개 연결표 및 전체 테이블·API·이벤트 조사 목록)는 내용 손실 없이 보존했다.

- 이 문서의 41개 카테고리 ID와 테이블·API 식별자는 기존 정적 조사 목록에 대조했다. 운영 집합 검증을 대신하지 않는다.
- 작성 과정에서 서비스 코드·운영 설정·DB·ES·Kafka·배포는 변경하지 않았다. 작성한 것은 지시서와 문서 목차다.
- Claude 세션에 메시지를 보내거나 다른 컴퓨터에서 작업을 실행하지 않았다. 사용자가 이 MD를 전달하면 그 세션에서 §0부터 진행한다.
- 이 문서는 이전 지시서를 대체하는 독립본이다. 별도 부록 파일·원본 JSON·작성 PC 경로가 없어도 지시와 조사 결과를 읽을 수 있다.
- 수록 검증 기준: 카테고리 41개, 테이블 정의 453개, 계약 operation 1116개. 공통 메시징 표와 외부 원천은 별도 설명 포함.
