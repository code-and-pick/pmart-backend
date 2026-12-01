// hybrid-query-service(2026-12-01 이름 바꿈, 전: rag-query-service): 새 RAG 질문 검색(ADR-0099, 2026-11-28) — ES-First 하이브리드의 질문 쪽.
// ES BM25 먼저 → SearchConfidenceEvaluator(CPU 규칙: 핵심어 비율·상대 점수 차 등)가 안전하면 ES 에서 끝(상위 3 카드),
// 아니면 embedding-service 벡터 검색과 RRF 로 합치고 벡터 코사인으로 답변 불가 판정. ③ 생성(LLM)은 아직 없음. DB·Kafka 없음.
plugins {
    id("pmart.spring-service")
}

pmartOpenApi {
    basePackage.set("com.pmart.hybridquery")
    // 0.6.0(2026-11-30 ADR-0104 초안): 상품 검색 응답을 search-service 와 똑같이 — 계약에서 생성(질문 검색 경로는 지금처럼 컨트롤러가 직접)
}

dependencies {
    implementation(project(":libraries:common-web"))
    implementation(project(":libraries:common-security")) // 화면용 질문 API — 토큰 주체로 범위를 정한다(ADR-0099)
    implementation(project(":libraries:common-observability"))
    implementation(libs.bundles.service.observability)
    implementation(libs.bundles.service.data) // 2026-12-01 BR-115 — FAQ 의견·채팅 이력·답변 다시 보기(rag_query DB)

    "integrationTestImplementation"(project(":libraries:common-test")) // TestJwt·PostgresContainerSupport
    "integrationTestImplementation"(libs.spring.boot.starter.jdbc) // 시험에서 저장 확인
    "integrationTestImplementation"(libs.wiremock.spring.boot) // embedding-service 벡터 검색 흉내(ES 는 Testcontainers)
}

jib {
    container {
        mainClass = "com.pmart.hybridquery.HybridQueryServiceApplication"
    }
}
