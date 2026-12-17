-- 표준 Web Push(VAPID) 구독과 발송 이력(계약 6.3~6.5, 데이터 모델 3.5).
-- 구독 endpoint와 키는 애플리케이션에서 AES-GCM으로 암호화해 저장하고, 조회·중복 판단은 HMAC-SHA256 해시로 한다.

ALTER TABLE notification_preferences
    ADD COLUMN web_push_enabled BOOLEAN NOT NULL DEFAULT FALSE AFTER daily_target_exceeded_enabled;

CREATE TABLE push_subscriptions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    endpoint_hash BINARY(32) NOT NULL,
    endpoint_enc VARBINARY(4200) NOT NULL,
    p256dh_enc VARBINARY(255) NOT NULL,
    auth_enc VARBINARY(255) NOT NULL,
    expires_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    last_success_at DATETIME(3) NULL,

    UNIQUE KEY uk_push_subscriptions_endpoint_hash (endpoint_hash),
    INDEX idx_push_subscriptions_user (user_id, id),

    CONSTRAINT fk_push_subscriptions_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 알림 x 구독별 전달 시도. 구독이 지워져도(404/410, 사용자 해제) 이력은 남기고 push_subscription_id만 NULL이 된다.
CREATE TABLE notification_deliveries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    notification_id BIGINT NOT NULL,
    push_subscription_id BIGINT NULL,
    channel ENUM('WEB_PUSH') NOT NULL DEFAULT 'WEB_PUSH',
    status ENUM('PENDING', 'SENT', 'RETRY_WAIT', 'FAILED_PERMANENT', 'SUBSCRIPTION_GONE') NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    last_status_code INT NULL,
    last_error_code VARCHAR(64) NULL,
    provider_message_id VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    sent_at DATETIME(3) NULL,

    UNIQUE KEY uk_notification_deliveries_target (notification_id, push_subscription_id),
    INDEX idx_notification_deliveries_due (status, next_attempt_at),

    CONSTRAINT fk_notification_deliveries_notification
        FOREIGN KEY (notification_id)
        REFERENCES notifications(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_notification_deliveries_subscription
        FOREIGN KEY (push_subscription_id)
        REFERENCES push_subscriptions(id)
        ON DELETE SET NULL
        ON UPDATE RESTRICT,

    CONSTRAINT chk_notification_deliveries_attempts
        CHECK (attempt_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
