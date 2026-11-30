-- BR-115 ①②(2026-12-01): 채팅 이력·답변 다시 보기·질문 기록(ADR-0105). 질문 원문은 저장하지 않는다(사용자 결정).
-- 본인 것만 본다(owner_subject = 토큰 주체). 마지막 질문에서 14일 지나면 대화째 지운다(답 기록은 CASCADE).
CREATE TABLE rag_chat_session (
    session_id     varchar(40)   NOT NULL,
    owner_subject  varchar(128)  NOT NULL,
    owner_type     varchar(10)   NOT NULL,      -- CUSTOMER / OPERATOR
    title          varchar(80),                 -- 첫 답 앞부분·첫 근거 제목·"주문 문의"
    created_at     timestamptz   NOT NULL,
    last_asked_at  timestamptz   NOT NULL,      -- 보존 기간 기준
    CONSTRAINT pk_rag_chat_session PRIMARY KEY (session_id)
);
CREATE INDEX ix_rag_chat_session_owner ON rag_chat_session (owner_subject, last_asked_at DESC);
CREATE INDEX ix_rag_chat_session_last ON rag_chat_session (last_asked_at);

CREATE TABLE rag_answer (
    answer_id       varchar(40)   NOT NULL,
    session_id      varchar(40)   NOT NULL REFERENCES rag_chat_session (session_id) ON DELETE CASCADE,
    owner_subject   varchar(128)  NOT NULL,
    exit            varchar(12)   NOT NULL,     -- ES / HYBRID / NO_ANSWER / ORDER
    answer          text,                       -- 답 문장(직원 생성만)
    answer_preview  varchar(130),
    citations       jsonb         NOT NULL,     -- [{documentId, sectionPath, heading, documentType, content(≤1000)}]
    citation_count  integer       NOT NULL,
    order_ids       jsonb         NOT NULL,     -- 주문 ID 만(상태·도착 시간 저장 안 함)
    orders_as_of    timestamptz,
    asked_at        timestamptz   NOT NULL,
    CONSTRAINT pk_rag_answer PRIMARY KEY (answer_id)
);
CREATE INDEX ix_rag_answer_owner ON rag_answer (owner_subject, asked_at DESC);
CREATE INDEX ix_rag_answer_session ON rag_answer (session_id, asked_at);
