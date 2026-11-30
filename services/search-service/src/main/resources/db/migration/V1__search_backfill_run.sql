-- 업무 검색 백필 실행 기록(ADR-0103 단계 D-1, 2026-11-30). 원천마다 한 줄 = 한 번의 실행. 개인정보 없음(주문 ID 커서·수·까닭만).
CREATE TABLE search_backfill_run (
    run_id       varchar(64)  NOT NULL,
    source       varchar(16)  NOT NULL,            -- ORDER
    state        varchar(16)  NOT NULL,            -- RUNNING · DONE · STOPPED · FAILED
    cursor_id    varchar(64),                      -- 마지막으로 끝낸 쪽의 끝 주문 ID
    pages        integer      NOT NULL DEFAULT 0,
    items        integer      NOT NULL DEFAULT 0,  -- 받은 주문 수
    written      integer      NOT NULL DEFAULT 0,  -- 문서를 바꾼 수
    stop_requested boolean    NOT NULL DEFAULT false,
    error        varchar(500),
    requested_by varchar(64),
    started_at   timestamptz  NOT NULL,
    updated_at   timestamptz  NOT NULL,
    finished_at  timestamptz,
    CONSTRAINT pk_search_backfill_run PRIMARY KEY (run_id)
);
-- 원천마다 RUNNING 은 하나만
CREATE UNIQUE INDEX ux_search_backfill_run_running ON search_backfill_run (source) WHERE state = 'RUNNING';
