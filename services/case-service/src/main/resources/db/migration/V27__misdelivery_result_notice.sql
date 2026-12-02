-- 0.44.0(2026-12-02 사용자 "결과는 나로"): 고객 오배송 문의의 결과(다시 보낸 상품 도착·환불 끝남)를 문의 대화에 시스템 안내로 남긴다.
-- reship_delivery_id: 그 사건의 재발송 배송(DeliveryCreated purpose MISDELIVERY_RESHIPMENT·caseId)
-- refund_intent_id: 고른 뒤 그 주문에 생긴 환불 의도(claim RefundIntentCreated kind ITEMS) — payment RefundResult SUCCESS 와 잇는다
-- result_noticed_at: 결과 안내를 남긴 시각(한 번만)
ALTER TABLE inquiry_misdelivery ADD COLUMN reship_delivery_id varchar(64);
ALTER TABLE inquiry_misdelivery ADD COLUMN refund_intent_id varchar(64);
ALTER TABLE inquiry_misdelivery ADD COLUMN result_noticed_at timestamptz;
CREATE INDEX ix_inquiry_misdelivery_reship ON inquiry_misdelivery (reship_delivery_id) WHERE reship_delivery_id IS NOT NULL;
CREATE INDEX ix_inquiry_misdelivery_refund ON inquiry_misdelivery (refund_intent_id) WHERE refund_intent_id IS NOT NULL;
CREATE INDEX ix_inquiry_misdelivery_order ON inquiry_misdelivery (order_id);
