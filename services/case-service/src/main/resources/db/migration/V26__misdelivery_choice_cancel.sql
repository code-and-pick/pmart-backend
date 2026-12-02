-- 오배송 문의 선택 대기 취소(2026-12-02, 계약 0.42.0 — 사용자 "가로 정리하고 서버도 고쳐줘").
-- 고객이 고르기 전에 그 문의가 닫히면(고객·상담원) 선택 대기를 취소하고 오배송 접수 건도 닫는다 — 5시간 자동 환불이 닫힌 문의에 걸리지 않게,
-- 같은 배송의 다음 신고가 새 오배송 흐름을 열 수 있게. 취소된 줄은 조회·자동 환불에서 빠진다(이력으로만 남음).
ALTER TABLE inquiry_misdelivery ADD COLUMN cancelled_at timestamptz;
ALTER TABLE inquiry_misdelivery ADD COLUMN cancel_reason varchar(40);
