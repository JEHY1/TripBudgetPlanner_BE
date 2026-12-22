-- 멤버도 영수증을 올리도록(결정 D48) 여행 FK를 (trip_id, user_id) -> trips(id, user_id)에서 trip_id -> trips(id)로 바꾼다.
-- receipts.user_id는 계속 올린 사람이다. 지금 행은 옛 FK를 만족하므로 새 FK도 만족한다. 색인은 그대로 둔다.
-- 한 ALTER 문이라 중간에 실패하면 전체가 되돌아간다. 이전 이미지는 이 FK에 기대지 않는다.
ALTER TABLE receipts
    ADD CONSTRAINT fk_receipts_trip
        FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    DROP FOREIGN KEY fk_receipts_trip_owner;
