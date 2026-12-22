-- 여행 알림을 멤버 모두가 받도록(결정 D48) 알림을 사람마다 만든다.
-- 1. 중복 방지 키를 사람마다 유일하게: 지금 키는 전체에서 유일하므로 (user_id, dedupe_key)는 항상 유일하다. 키 모양은 그대로다.
-- 2. 여행 FK를 (trip_id, user_id) -> trips(id, user_id)에서 trip_id -> trips(id)로: 멤버에게 간 알림은 user_id가 만든 사람이 아니다.
--    지금 행은 옛 FK를 만족하므로 새 FK도 만족한다. 옛 FK의 색인 (trip_id, user_id)은 남아 새 FK가 쓴다.
-- 3. 새 알림 종류 두 개를 ENUM 끝에 더한다.
-- 한 ALTER 문이라 중간에 실패하면 전체가 되돌아간다.
-- 이전 이미지: 중복을 DuplicateKeyException으로 거르는 방식이 새 유일 키에서도 같게 동작하고, type은 문자열로 읽는다.
ALTER TABLE notifications
    ADD UNIQUE KEY uk_notifications_user_dedupe (user_id, dedupe_key),
    DROP INDEX uk_notifications_dedupe_key,
    ADD CONSTRAINT fk_notifications_trip
        FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    DROP FOREIGN KEY fk_notifications_trip_owner,
    MODIFY COLUMN type ENUM(
        'DAILY_REPORT',
        'BUDGET_80_PERCENT',
        'BUDGET_EXCEEDED',
        'DAILY_TARGET_EXCEEDED',
        'TRIP_INVITATION',
        'TRIP_OWNERSHIP_TRANSFERRED'
    ) NOT NULL;
