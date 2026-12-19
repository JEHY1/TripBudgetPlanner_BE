-- 회원 탈퇴(결정 D38)로 receipts 행이 지워진 뒤 저장소에서 지울 영수증 이미지 목록.
-- 탈퇴 트랜잭션이 함께 넣고, 저장소에서 지운 뒤에만 행을 없앤다. 누구의 이미지였는지는 남기지 않는다.
CREATE TABLE receipt_image_deletions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    storage_key VARCHAR(512) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_receipt_image_deletions_storage_key (storage_key),
    INDEX idx_receipt_image_deletions_due (next_attempt_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
