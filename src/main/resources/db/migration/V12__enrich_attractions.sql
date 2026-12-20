-- 여행 도우미 챗봇이 쓸 장소 데이터(결정 D41). 축제 기간과 소개 열은 V1에 이미 있다.
-- 좌표는 WGS84. description_checked_at은 소개를 받아 본 시각이며, 원본에 소개가 없어도 남겨 같은 장소를 다시 부르지 않는다.
ALTER TABLE attractions
    ADD COLUMN longitude DECIMAL(10, 7) NULL,
    ADD COLUMN latitude DECIMAL(10, 7) NULL,
    ADD COLUMN description_checked_at DATETIME(3) NULL,
    ADD INDEX idx_attractions_type_event_end (external_content_type, event_end_date);

-- Asia/Seoul 날짜별 외부 호출 수. 재시작해도 하루 한도를 넘지 않게 DB에 둔다.
CREATE TABLE daily_call_counters (
    usage_date DATE NOT NULL,
    counter_key VARCHAR(80) NOT NULL,
    call_count INT NOT NULL DEFAULT 0,

    PRIMARY KEY (usage_date, counter_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 이미 적재된 관광지에도 좌표를 채우도록, 적재를 마친 관광타입은 다음 02:00 동기화에서 전체를 한 번 다시 받는다.
-- last_success_at을 그대로 두므로 기동 시 최초 적재는 다시 시작하지 않는다. 적재 중인 관광타입은 진행한 자리를 유지한다.
UPDATE attraction_sync_state
SET last_modified_cursor = NULL
WHERE scope_key LIKE 'contentType:%' AND last_success_at IS NOT NULL;
