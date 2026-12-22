-- 여행 공유(결정 D48): 초대받아 참여한 사람과 초대. 여행을 만든 사람은 계속 trips.user_id이고 이 표에 넣지 않는다.
-- 그래서 기존 여행은 옮길 것이 없고, 이전 이미지는 이 표를 모른 채 만든 사람 기준으로 그대로 동작한다.
-- FK를 CASCADE/SET NULL로 두는 이유: 이 표를 모르는 이전 이미지가 회원 탈퇴로 users나 trips 행을 지워도 막히지 않게 한다.
-- 되돌리기: 추가만 하므로 이전 이미지로 되돌리고 표는 그대로 둔다. docs/schema-migration-plan.md "V19~V22" 참고.
CREATE TABLE trip_members (
    trip_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'EDITOR',
    invited_by_user_id BIGINT NULL,
    joined_at DATETIME(3) NOT NULL,

    PRIMARY KEY (trip_id, user_id),
    INDEX idx_trip_members_user (user_id, trip_id),

    CONSTRAINT fk_trip_members_trip
        FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_members_user
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_members_invited_by
        FOREIGN KEY (invited_by_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT chk_trip_members_role
        CHECK (role IN ('EDITOR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 앱 초대(channel USER, invitee_user_id)와 링크 초대(channel LINK, token_hash). 링크 원문은 저장하지 않는다.
-- pending_invitee_user_id: 대기 중인 앱 초대일 때만 invitee_user_id와 같은 값이고 처리되면 애플리케이션이 NULL로 바꾼다.
-- 같은 사람에게 대기 중 초대가 둘 생기지 않게 하는 유일 키에 쓴다. invitee_user_id의 FK가 CASCADE라
-- MySQL은 이 값을 STORED 생성 컬럼으로 만들 수 없다.
CREATE TABLE trip_invitations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trip_id BIGINT NOT NULL,
    inviter_user_id BIGINT NULL,
    channel VARCHAR(10) NOT NULL,
    invitee_user_id BIGINT NULL,
    pending_invitee_user_id BIGINT NULL,
    token_hash BINARY(32) NULL,
    status VARCHAR(12) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    accepted_user_id BIGINT NULL,
    created_at DATETIME(3) NOT NULL,
    responded_at DATETIME(3) NULL,

    UNIQUE KEY uk_trip_invitations_token (token_hash),
    UNIQUE KEY uk_trip_invitations_pending (trip_id, pending_invitee_user_id),
    INDEX idx_trip_invitations_trip_status (trip_id, status, created_at),
    INDEX idx_trip_invitations_invitee (invitee_user_id, status, created_at),

    CONSTRAINT fk_trip_invitations_trip
        FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_invitations_inviter
        FOREIGN KEY (inviter_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT fk_trip_invitations_invitee
        FOREIGN KEY (invitee_user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_invitations_pending_invitee
        FOREIGN KEY (pending_invitee_user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_invitations_accepted
        FOREIGN KEY (accepted_user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT chk_trip_invitations_channel
        CHECK (channel IN ('USER', 'LINK')),
    CONSTRAINT chk_trip_invitations_status
        CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
