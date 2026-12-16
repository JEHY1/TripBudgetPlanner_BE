ALTER TABLE trips
    ADD COLUMN budget_version BIGINT NOT NULL DEFAULT 0,
    ADD UNIQUE KEY uk_trips_id_user_id (id, user_id);

ALTER TABLE expenses
    ADD COLUMN deleted_at DATETIME(3) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD UNIQUE KEY uk_expenses_id_trip_id (id, trip_id),
    ADD INDEX idx_expenses_trip_deleted_spent (trip_id, deleted_at, spent_on);

ALTER TABLE reports
    ADD UNIQUE KEY uk_reports_id_trip_id (id, trip_id);

CREATE TABLE refresh_sessions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash BINARY(32) NOT NULL,
    family_id BINARY(16) NOT NULL,
    issued_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    revoked_at DATETIME(3) NULL,
    replaced_by_id BIGINT NULL,
    device_label VARCHAR(100) NULL,
    created_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_refresh_sessions_token_hash (token_hash),
    INDEX idx_refresh_sessions_user_revoked (user_id, revoked_at),
    INDEX idx_refresh_sessions_family (family_id),
    INDEX idx_refresh_sessions_expires (expires_at),

    CONSTRAINT fk_refresh_sessions_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_refresh_sessions_replaced_by
        FOREIGN KEY (replaced_by_id)
        REFERENCES refresh_sessions(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_refresh_sessions_expiry
        CHECK (expires_at > issued_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE receipts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    trip_id BIGINT NOT NULL,
    storage_key VARCHAR(512) NOT NULL,
    mime_type VARCHAR(100) NOT NULL,
    file_size BIGINT UNSIGNED NOT NULL,
    content_sha256 BINARY(32) NOT NULL,
    status ENUM(
        'UPLOADED',
        'PROCESSING',
        'REVIEW_REQUIRED',
        'CONFIRMED',
        'FAILED',
        'CANCELLED',
        'EXPIRED'
    ) NOT NULL DEFAULT 'UPLOADED',
    merchant_name VARCHAR(200) NULL,
    transaction_date DATE NULL,
    currency CHAR(3) NULL,
    total_amount BIGINT NULL,
    ocr_payload JSON NULL,
    confidence_payload JSON NULL,
    ocr_provider VARCHAR(100) NULL,
    ocr_error_code VARCHAR(100) NULL,
    expense_id BIGINT NULL,
    uploaded_at DATETIME(3) NOT NULL,
    processed_at DATETIME(3) NULL,
    confirmed_at DATETIME(3) NULL,
    image_expires_at DATETIME(3) NULL,
    image_deleted_at DATETIME(3) NULL,
    deleted_at DATETIME(3) NULL,

    UNIQUE KEY uk_receipts_storage_key (storage_key),
    UNIQUE KEY uk_receipts_expense (expense_id),
    INDEX idx_receipts_trip_status (trip_id, status, uploaded_at),
    INDEX idx_receipts_owner_trip_hash (user_id, trip_id, content_sha256),

    CONSTRAINT fk_receipts_trip_owner
        FOREIGN KEY (trip_id, user_id)
        REFERENCES trips(id, user_id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_receipts_expense_trip
        FOREIGN KEY (expense_id, trip_id)
        REFERENCES expenses(id, trip_id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_receipts_file_size
        CHECK (file_size BETWEEN 1 AND 10485760),

    CONSTRAINT chk_receipts_total_amount
        CHECK (total_amount IS NULL OR total_amount >= 0),

    CONSTRAINT chk_receipts_expense_status
        CHECK (
            (expense_id IS NULL AND status <> 'CONFIRMED')
            OR (expense_id IS NOT NULL AND status = 'CONFIRMED')
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE idempotency_operations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    operation_scope VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    key_digest BINARY(32) NOT NULL,
    request_fingerprint BINARY(32) NOT NULL,
    state ENUM('IN_PROGRESS', 'SUCCEEDED', 'FAILED') NOT NULL,
    response_status SMALLINT UNSIGNED NULL,
    response_envelope_encrypted MEDIUMBLOB NULL,
    resource_type VARCHAR(80) NULL,
    resource_id VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3) NULL,
    response_expires_at DATETIME(3) NULL,
    tombstone_expires_at DATETIME(3) NULL,
    last_error_code VARCHAR(100) NULL,

    UNIQUE KEY uk_idempotency_user_scope_digest
        (user_id, operation_scope, key_digest),
    INDEX idx_idempotency_tombstone_expires (tombstone_expires_at),
    INDEX idx_idempotency_resource (resource_type, resource_id),

    CONSTRAINT fk_idempotency_operations_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_idempotency_completion
        CHECK (
            (state = 'IN_PROGRESS' AND completed_at IS NULL)
            OR (state <> 'IN_PROGRESS' AND completed_at IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE notifications (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    trip_id BIGINT NULL,
    report_id BIGINT NULL,
    type ENUM(
        'DAILY_REPORT',
        'BUDGET_80_PERCENT',
        'BUDGET_EXCEEDED',
        'DAILY_TARGET_EXCEEDED'
    ) NOT NULL,
    dedupe_key VARCHAR(255) NOT NULL,
    title VARCHAR(200) NOT NULL,
    body VARCHAR(1000) NOT NULL,
    payload_version INT NOT NULL DEFAULT 1,
    payload JSON NOT NULL,
    created_at DATETIME(3) NOT NULL,
    read_at DATETIME(3) NULL,

    UNIQUE KEY uk_notifications_dedupe_key (dedupe_key),
    INDEX idx_notifications_user_created (user_id, created_at, id),
    INDEX idx_notifications_user_unread (user_id, read_at, created_at, id),

    CONSTRAINT fk_notifications_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_notifications_trip_owner
        FOREIGN KEY (trip_id, user_id)
        REFERENCES trips(id, user_id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_notifications_report_trip
        FOREIGN KEY (report_id, trip_id)
        REFERENCES reports(id, trip_id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_notifications_report_trip
        CHECK (report_id IS NULL OR trip_id IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE notification_preferences (
    user_id BIGINT PRIMARY KEY,
    daily_report_in_app_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    budget_80_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    budget_exceeded_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    daily_target_exceeded_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Seoul',
    updated_at DATETIME(3) NOT NULL,

    CONSTRAINT fk_notification_preferences_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE attraction_sync_state (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source VARCHAR(50) NOT NULL,
    scope_key VARCHAR(200) NOT NULL,
    last_modified_cursor VARCHAR(255) NULL,
    last_success_at DATETIME(3) NULL,
    last_job_execution_id BIGINT NULL,
    updated_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_attraction_sync_state_source_scope (source, scope_key),
    INDEX idx_attraction_sync_state_last_success (last_success_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
