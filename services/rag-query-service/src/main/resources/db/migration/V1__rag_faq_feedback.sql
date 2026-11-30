-- BR-115 ④(2026-12-01): 고객 FAQ 답 의견 — 한 고객 한 FAQ 에 하나(다시 누르면 마지막 값). 글은 받지 않는다.
CREATE TABLE rag_faq_feedback (
    account_id  varchar(64)  NOT NULL,
    faq_id      varchar(80)  NOT NULL,
    helpful     boolean      NOT NULL,
    updated_at  timestamptz  NOT NULL,
    CONSTRAINT pk_rag_faq_feedback PRIMARY KEY (account_id, faq_id)
);
CREATE INDEX ix_rag_faq_feedback_faq ON rag_faq_feedback (faq_id);
