-- 영수증 확정 때 사용자가 확인한 상호를 소비에 스냅샷으로 저장한다. 영수증이나 이미지가 지워져도 소비에 상호가 남는다.
-- 영수증 없이 만든 소비는 NULL이다.
ALTER TABLE expenses
    ADD COLUMN merchant_name VARCHAR(200) NULL AFTER place_name;

-- 이미 영수증과 연결된 소비는 확정 때 영수증에 저장한 상호로 채운다. 빈 상호는 NULL로 둔다.
UPDATE expenses e
    JOIN receipts r ON r.trip_id = e.trip_id AND r.expense_id = e.id
SET e.merchant_name = r.merchant_name
WHERE r.status = 'CONFIRMED' AND e.merchant_name IS NULL AND TRIM(r.merchant_name) <> '';
