-- 첫 로그인 튜토리얼을 끝낸(또는 건너뛴) 시각(결정 D49). NULL이면 아직 끝내지 않은 사용자다.
-- 기본값이 NULL이라 이 컬럼을 모르는 이전 이미지의 가입 INSERT도 그대로 된다.
ALTER TABLE users
    ADD COLUMN tutorial_completed_at DATETIME(3) NULL;

-- 이미 있는 사용자에게 갑자기 뜨지 않도록 끝낸 것으로 채운다. updated_at 등 다른 값은 바꾸지 않는다.
UPDATE users
SET tutorial_completed_at = UTC_TIMESTAMP(3)
WHERE tutorial_completed_at IS NULL;
