ALTER TABLE trips
    ADD COLUMN deleted_at DATETIME(3) NULL,
    ADD INDEX idx_trips_user_deleted_start (user_id, deleted_at, start_date);
