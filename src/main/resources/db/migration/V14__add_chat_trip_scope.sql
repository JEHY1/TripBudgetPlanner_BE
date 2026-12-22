-- 여행마다 챗봇 대화를 하나로 만들기 위한 컬럼과, 합치기(V15) 전 연결을 남기는 표(결정 D43).
-- scope_trip_id: 여행 ID, "여행 없음"은 0. NULL이면 묶음에 들지 않는 대화다(V15 전에 이미 삭제된 여행의 대화, 기한이 지난 대화,
-- 이 컬럼을 모르는 이전 이미지가 만든 대화). NULL은 중복될 수 있으므로 이전 이미지로 되돌려도 유일성 제약과 충돌하지 않는다.
-- trip_id로 만든 생성 컬럼을 쓰지 않는 이유: trip_id의 FK가 ON DELETE SET NULL이라 STORED 생성 컬럼은 MySQL이 허용하지 않고,
-- 여행 행이 지워져 null이 되면 "여행 없음" 묶음과 섞인다.
-- 되돌리기: 추가만 하므로 이전 이미지로 되돌리고 스키마는 그대로 둔다. docs/schema-migration-plan.md "V14, V15" 참고.
ALTER TABLE chat_conversations
    ADD COLUMN scope_trip_id BIGINT NULL,
    ADD UNIQUE KEY uk_chat_conversations_user_scope (user_id, scope_trip_id);

-- 합친 대화의 원래 값. 합쳐서 남은 대화가 지워지면(사용자 삭제, 여행 삭제, 30일 만료, 탈퇴) 함께 지워진다.
CREATE TABLE chat_merge_conversations (
    conversation_id BIGINT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    trip_id BIGINT NULL,
    title VARCHAR(120) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    last_message_at DATETIME(3) NOT NULL,
    merged_into_id BIGINT NOT NULL,

    INDEX idx_chat_merge_conversations_last (last_message_at),

    CONSTRAINT fk_chat_merge_conversations_target
        FOREIGN KEY (merged_into_id) REFERENCES chat_conversations(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE chat_merge_turns (
    turn_id BIGINT PRIMARY KEY,
    conversation_id BIGINT NOT NULL,

    CONSTRAINT fk_chat_merge_turns_turn
        FOREIGN KEY (turn_id) REFERENCES chat_turns(id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_merge_turns_conversation
        FOREIGN KEY (conversation_id) REFERENCES chat_merge_conversations(conversation_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
