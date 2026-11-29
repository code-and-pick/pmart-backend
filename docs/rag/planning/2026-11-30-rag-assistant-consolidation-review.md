# 리뷰 — 옛 도우미 서비스·새 RAG 통합 설계안

- 대상: [`2026-11-30-rag-assistant-consolidation.md`](2026-11-30-rag-assistant-consolidation.md)(사용자가 준 설계안 원문)
- 리뷰: **Claude(PC 1 백엔드 세션, Claude Opus 5.5)**, 2026-11-30 — 사용자 "이 문서 리뷰해줘"
- 근거: 이 저장소의 소스·설정·ADR 을 읽어 대조했다(실행·측정은 하지 않음). 대조한 것 — ADR-0051·0097, `deploy/lan/.config-repo` 의 게이트웨이 경로·두 서비스 `knowledge.source`, 두 서비스의 `application` 클래스·Kafka 구독·정기 작업, `contracts/openapi/` 세 계약.
- 상태: 리뷰 의견. 결정은 사용자가 한다.

## 좋은 점
- 옛 두 서비스를 "RAG 서비스"가 아니라 **업무 API + RAG 를 묶은 도우미**로 본 것이 맞다(FAQ·최근 주문·대화 이력·상담 도우미는 RAG 가 아니다).
- 문서 적재(integration·chunking·embedding)를 따로 두는 것, DB 통합과 서비스 통합을 다른 단계로 나눈 것, 측정 항목(P50/P95/P99·메모리·장애 영향)이 맞다.
- RAG 앱 컨테이너 6 → 4 계산이 맞다(integration·chunking·embedding·rag-query·ai-assistant·customer-assistant → 앞 셋 + 통합 하나).
- 두 서비스에 같은 이름의 클래스(`AnswerGenerator`·`GenerativeAnswerGenerator`·`ExtractiveAnswerGenerator`·`CitationRecord`·`Retriever`·`KnowledgeIndexing` 등)가 따로 있어, 합치면 중복이 실제로 줄어든다.

## 고칠 점
1. **기존 결정 두 개를 뒤집는데 언급이 없다.**
   - ADR-0051(2026-11-09 사용자 결정)은 운영자용·고객용 서비스와 pgvector DB·계정을 나눴다. 이유: 고객 부하·장애가 운영자 도구에 번지지 않게, 배포·확장을 따로, **내부 문서가 고객 답에 섞일 길을 서비스 단계에서 없앤다**. 처음 계획이던 "한 서비스·한 DB 에서 범위(WHERE)로 거르기"를 버린 결정이다 — 이 설계안 §8 의 대응("권한 및 검색 범위 강제 분리")이 그 버린 방식이다.
   - ADR-0097(새 RAG 는 새 서비스로, 옛 두 서비스 제외)도 바뀐다.
   - → 둘을 대체하는 새 ADR 과 "왜 다시 합치는지"(메모리·운영 부담 등)가 필요하다.
2. **통합 서비스의 바탕이 앞뒤가 다르다.** §5 는 `rag-query-service` 가 기반, §6 은 `ai-assistant-service/` 아래 패키지. 하나로 정한다(게이트웨이 경로·Eureka 이름·계약 파일·설정 파일 이름이 이것을 따른다).
3. **병목은 JVM 이 아니라 Ollama 다.** pc2 의 Ollama 는 CPU 상한이 있는 모델 서버 하나다. JVM 안에서 스레드 풀을 나눠도 고객 질문은 Ollama 대기열에서 운영자 질문 뒤에 선다 → Ollama 호출 앞에서 범위별 동시 요청 수를 따로 제한해야 한다. 같은 PC 안의 HTTP 호출은 수 ms, 답 생성은 초 단위라 통합의 실제 이득은 **속도보다 메모리·운영 부담**으로 적는 게 정확하다.
4. **옛 서비스의 정책이 보존 목록에 없다.** ADR-0051 결정 대기 표에서 사용자가 정한 것 — C2 회원만(비회원 403), C3 고객별 제한(1분 5개·하루 50개, 서울 자정), C4 근거 없음이면 고객센터 문의(case-service `/inquiries`)로 연결, C5 질문 원문 저장 안 함(해시만), C6 최근 주문에서 고르고 상태는 정해진 문장으로. 옮길 때 빠지기 쉬우니 목록에 넣는다.
5. **빠진 이전 대상**
   - 두 서비스의 승인 이벤트 구독(ApprovalDecided 중 RAG_DOCUMENT, `KnowledgeApprovals`)과 정기 작업(`KnowledgeIndexing`·`KnowledgeJobs` — 색인, ai-assistant 의 1분마다 공유 문서 맞추기). 잠그거나 끄는 방법도 정한다. 이벤트를 조용히 버리면 승인 건이 "반영 대기"로 남으니 실패 회신이 낫다.
   - 게이트웨이 경로 `/api/v1/assistant/**`·`/api/v1/customer-assistant/**` 를 새 서비스로(경로를 그대로 두면 앱은 안 바뀐다).
   - 계약 `ai-assistant-service.yaml`·`customer-assistant-service.yaml`, 서비스 목록(`service-map.md` 57개), 이벤트 목록(`events.md`), PC 영역 표(`pc-split.md` 의 rag 영역 담당).
   - 한 앱에 DataSource 둘 + 마이그레이션 둘(지금 rag-query 는 DB 가 없다). 합친 서비스가 두 DB 의 주인이 되는 것을 ADR 에 적는다.
6. **§7 의 "FAQ DB 조회"가 "pmart-all-docs 단일 정본"과 맞지 않는다.** 옛 서비스는 `knowledge.source: db` 이고, 저장소에서 **없는 문서만** 가져온다(`KnowledgeJobs` 주석). GitHub 를 정본으로 두고 백오피스 수정을 잠그면 FAQ 를 고칠 길이 없어진다 → FAQ 도 새 색인(documentType FAQ) 또는 GitHub 에서 읽게 한다.
7. **"질문 유형 분류"는 옛 구조에 없는 새 부품이다.** 옛 고객 상담은 화면에서 "주문 건 문의"를 고르는 방식(C6)이다. 분류를 LLM 으로 하면 호출이 하나 늘어 느려진다 — 화면 선택을 유지하는 편이 낫다.
8. 작은 것
   - §4 "공통 라이브러리" 방식은 CLAUDE.md 의 `libraries/` 업무 로직 금지 규칙에 걸려 실제 선택지가 되기 어렵다.
   - 문서 이름이 "바로픽", 저장소 문서는 "PMart" — 의도가 아니면 맞춘다.
   - §1 그림은 문서 스스로 말하듯 실제 호출 경로가 아니다(지금 옛 두 서비스는 rag-query 를 부르지 않는다).

## 그 밖에 알고 시작할 것
- 통합이 끝날 때까지 옛 두 서비스를 다시 켜야 하면 pc2 메모리를 다시 쓴다(2026-11-29 중지로 약 1GB 회수).
- 문서 수정 잠금 설정은 지금 없다 — `knowledge.source: files` 는 화면에 경고만 띄우고 저장을 막지 않는다(백오피스 `KnowledgeDocumentsPage`). 코드가 필요하다.
- 검색을 새 구조로 바꾸면 근거·"답 없음" 기준이 달라져 답 품질을 다시 측정해야 한다(2026-11-29 고객 답 생성은 측정에서 틀린 답이 나와 켜지 않았다). 옛 방식과 비교할 기준값도 옛 서비스를 다시 켜야 잴 수 있다.

## 종합
RAG 를 새 구조로 일원화한다는 사용자 방향에는 맞는 설계다. 다만 1·2·3 을 고치지 않으면 예전에 나눈 이유(고객·운영자 문서 섞임, 부하 전파)가 다시 생긴다. 고친 뒤 새 ADR 로 확정하는 순서를 권한다.
