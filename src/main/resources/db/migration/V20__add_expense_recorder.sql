-- 지출을 기록한 사람(결정 D48). 세 경우를 구분한다.
--   recorded_by_tracked = FALSE                         : 이 기능 전에 만든 지출(또는 이전 이미지가 만든 지출). "알 수 없음"
--   recorded_by_tracked = TRUE, recorded_by_user_id 있음 : 기록한 사람
--   recorded_by_tracked = TRUE, recorded_by_user_id NULL : 기록한 사람이 회원 탈퇴함. "탈퇴한 사용자"
-- 탈퇴는 users 행 삭제의 ON DELETE SET NULL로 비워진다. 이전 이미지가 탈퇴를 처리해도 같은 결과다.
-- 기존 행은 기본값 FALSE라 데이터를 고치지 않는다. 한 문장이라 실패하면 전체가 되돌아간다.
ALTER TABLE expenses
    ADD COLUMN recorded_by_user_id BIGINT NULL AFTER merchant_name,
    ADD COLUMN recorded_by_tracked BOOLEAN NOT NULL DEFAULT FALSE AFTER recorded_by_user_id,
    ADD CONSTRAINT fk_expenses_recorded_by
        FOREIGN KEY (recorded_by_user_id) REFERENCES users(id) ON DELETE SET NULL;
