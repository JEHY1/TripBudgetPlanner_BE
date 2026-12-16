CREATE TABLE auth_login_rate_limits (
    scope_hash BINARY(32) PRIMARY KEY,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    window_started_at DATETIME(3) NOT NULL,
    blocked_until DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL,

    INDEX idx_auth_login_rate_limits_updated (updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
