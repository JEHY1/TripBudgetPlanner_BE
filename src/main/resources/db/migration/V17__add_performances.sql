-- 공연 정보와 공연 담기(결정 D46). 표와 null 가능한 열을 추가만 한다.
-- 되돌리기: PERFORMANCE_ENABLED=false로 끄거나 이전 이미지로 되돌린다. 표와 열은 그대로 둔다.
-- performance_id를 지우면 사용자가 담은 공연의 연결이 사라지므로 지우지 않는다.
CREATE TABLE performances (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_id VARCHAR(20) NOT NULL,
    name VARCHAR(200) NOT NULL,
    venue_name VARCHAR(200) NULL,
    region_id BIGINT NULL,
    sigungu_name VARCHAR(50) NULL,
    genre_name VARCHAR(50) NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    price_text TEXT NULL,
    -- null: 요금 안내를 아직 받지 않음, UNKNOWN: 받았지만 금액을 읽지 못함
    price_state VARCHAR(20) NULL,
    sort_amount BIGINT NULL,
    link_url VARCHAR(1000) NULL,
    detail_checked_at DATETIME(3) NULL,
    last_seen_at DATETIME(3) NOT NULL,
    -- 기간이 남았는데 제공처 목록에서 처음 빠진 시각
    missing_since DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_performances_external (external_id),
    INDEX idx_performances_region_dates (region_id, end_date, start_date),
    INDEX idx_performances_dates (end_date, start_date),
    CONSTRAINT fk_performances_region FOREIGN KEY (region_id) REFERENCES regions(id),
    CONSTRAINT chk_performances_dates CHECK (start_date <= end_date),
    CONSTRAINT chk_performances_price CHECK (
        (price_state IS NULL AND sort_amount IS NULL)
        OR (price_state = 'UNKNOWN' AND sort_amount IS NULL)
        OR (price_state = 'FREE' AND sort_amount IS NOT NULL AND sort_amount = 0)
        OR (price_state = 'PAID' AND sort_amount IS NOT NULL AND sort_amount > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 목록을 끝까지 받은 마지막 실행. 한 행만 쓴다.
CREATE TABLE performance_sync_state (
    id TINYINT PRIMARY KEY,
    list_completed_at DATETIME(3) NOT NULL,
    collected_through DATE NOT NULL,
    CONSTRAINT chk_performance_sync_state_single CHECK (id = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE trip_places
    ADD COLUMN performance_id BIGINT NULL,
    ADD UNIQUE KEY uk_trip_places_trip_performance (trip_id, performance_id),
    ADD CONSTRAINT fk_trip_places_performance
        FOREIGN KEY (performance_id) REFERENCES performances(id)
        ON DELETE RESTRICT ON UPDATE RESTRICT,
    ADD CONSTRAINT chk_trip_places_one_source
        CHECK (attraction_id IS NULL OR performance_id IS NULL);
