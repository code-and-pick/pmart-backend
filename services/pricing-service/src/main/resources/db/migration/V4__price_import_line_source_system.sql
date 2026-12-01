-- 2026-12-01: 가격 일괄 등록 묶음 안에 출처(source.system)가 섞일 수 있다(seed-v2 — bmart-capture·pmart-reference·pmart-seed·pmart-backoffice).
-- 예전에는 묶음 첫 행의 출처 하나로 모든 행의 SKU 를 찾아 다른 출처 행이 SKU_NOT_FOUND 였다(PC 6 504 중 18행). 행마다 자기 출처를 둔다.
ALTER TABLE price_import_line ADD COLUMN source_system varchar(64);
UPDATE price_import_line l SET source_system = b.source_system FROM price_import_batch b WHERE l.batch_id = b.batch_id;
