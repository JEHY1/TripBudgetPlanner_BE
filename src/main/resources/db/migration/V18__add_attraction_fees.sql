-- 관광지, 문화시설, 축제의 입장료 안내(결정 D47). 표를 추가만 한다.
-- 되돌리기: ATTRACTION_FEE_ENABLED=false로 끄거나 이전 이미지로 되돌린다. 표는 그대로 둔다.
-- 다시 받을 수 있는 값만 있고 사용자 데이터는 없다.
CREATE TABLE attraction_fees (
    attraction_id BIGINT PRIMARY KEY,
    -- 행이 없으면 아직 확인하지 않은 것, null이면 확인했지만 안내가 없는 것
    fee_text TEXT NULL,
    checked_at DATETIME(3) NOT NULL,
    CONSTRAINT fk_attraction_fees_attraction FOREIGN KEY (attraction_id) REFERENCES attractions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
