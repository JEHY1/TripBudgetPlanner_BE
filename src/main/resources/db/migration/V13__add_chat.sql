-- 여행 도우미 챗봇의 대화와 하루 질문 수(결정 D42). 서비스 전체 한도는 V12의 daily_call_counters로 센다.
CREATE TABLE chat_conversations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    trip_id BIGINT NULL,
    title VARCHAR(120) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    last_message_at DATETIME(3) NOT NULL,

    INDEX idx_chat_conversations_user_last (user_id, last_message_at, id),
    INDEX idx_chat_conversations_last (last_message_at),

    CONSTRAINT fk_chat_conversations_user
        FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_chat_conversations_trip
        FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 질문 하나와 그 답변. (user_id, key_digest)가 같은 요청의 중복 처리를 막는다.
-- 질문과 답변 본문은 성공했을 때만 저장한다. places에는 장소 ID와 추천 이유만 두고 나머지는 조회할 때 attractions에서 읽는다.
CREATE TABLE chat_turns (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    conversation_id BIGINT NULL,
    key_digest BINARY(32) NOT NULL,
    request_fingerprint BINARY(32) NOT NULL,
    state VARCHAR(20) NOT NULL,
    error_code VARCHAR(40) NULL,
    question TEXT NULL,
    answer TEXT NULL,
    places JSON NULL,
    notices JSON NULL,
    sources JSON NULL,
    prompt_tokens INT NULL,
    completion_tokens INT NULL,
    elapsed_ms INT NULL,
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3) NULL,

    UNIQUE KEY uk_chat_turns_user_key (user_id, key_digest),
    INDEX idx_chat_turns_conversation (conversation_id, state, created_at, id),
    INDEX idx_chat_turns_user_state (user_id, state),
    INDEX idx_chat_turns_created (created_at),

    CONSTRAINT fk_chat_turns_user
        FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_chat_turns_conversation
        FOREIGN KEY (conversation_id) REFERENCES chat_conversations(id) ON DELETE CASCADE,
    CONSTRAINT chk_chat_turns_state
        CHECK (state IN ('IN_PROGRESS', 'SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Asia/Seoul 날짜별 사용자 질문 수.
CREATE TABLE chat_daily_usage (
    user_id BIGINT NOT NULL,
    usage_date DATE NOT NULL,
    request_count INT NOT NULL DEFAULT 0,

    PRIMARY KEY (user_id, usage_date),
    INDEX idx_chat_daily_usage_date (usage_date),

    CONSTRAINT fk_chat_daily_usage_user
        FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
