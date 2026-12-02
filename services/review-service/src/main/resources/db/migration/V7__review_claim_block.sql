-- 반품·환불·취소 신청 품목 리뷰 막기(2026-12-02 BR-119, 계약 0.10.0 — 사용자 "위 제안대로 진행해. 교환은 리뷰 남기고").
-- claim-service ClaimOpened(type CANCEL·RETURN — EXCHANGE 는 막지 않음)의 주문 줄마다 한 행. 일부 수량만 신청해도 그 품목 전체를 막는다.
-- ClaimClosed 가 환불 없이 끝나면(철회·거절·회수비 미결제·기한 만료 등) blocking = false 로 다시 연다. 환불·반품 완료면 그대로 막는다.
-- 이미 쓴 리뷰는 건드리지 않는다(지금 규칙 그대로).
CREATE TABLE review_claim_block (
    claim_id       varchar(64)  NOT NULL,
    order_line_id  varchar(80)  NOT NULL,
    order_id       varchar(64)  NOT NULL,
    claim_type     varchar(16)  NOT NULL,
    blocking       boolean      NOT NULL,
    opened_at      timestamptz  NOT NULL,
    closed_at      timestamptz,
    outcome        varchar(40),
    CONSTRAINT pk_review_claim_block PRIMARY KEY (claim_id, order_line_id)
);
CREATE INDEX ix_review_claim_block_line ON review_claim_block (order_line_id) WHERE blocking;

-- 클레임이 닫혔다는 사실(ClaimOpened 보다 먼저 오면 열 때 바로 닫힌 것으로 둔다 — 같은 클레임은 같은 파티션이라 드물다)
CREATE TABLE review_claim_closed (
    claim_id   varchar(64)  NOT NULL,
    outcome    varchar(40)  NOT NULL,
    closed_at  timestamptz  NOT NULL,
    CONSTRAINT pk_review_claim_closed PRIMARY KEY (claim_id)
);
