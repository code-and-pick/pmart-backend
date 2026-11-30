-- IV-11(2026-11-30): 센터×SKU 판매 가능 수량을 마지막으로 낸 값(SkuAvailabilityChanged). 발행기가 주기마다 다시 계산해 다를 때만 새 버전.
-- 내보내기(GET /internal/availability-exports)는 이 표를 그대로 준다(다시 계산하지 않는다).
CREATE TABLE sku_availability_publication (
    mfc_id                    varchar(64)  NOT NULL,
    sku                       varchar(32)  NOT NULL,
    product_id                varchar(64),
    available_qty             integer      NOT NULL,
    shippable_available_qty   integer,                 -- null = 출하 가능 판정 불가
    handling_enabled          boolean      NOT NULL,
    version                   bigint       NOT NULL,
    changed_at                timestamptz  NOT NULL,
    CONSTRAINT pk_sku_availability_publication PRIMARY KEY (mfc_id, sku)
);
