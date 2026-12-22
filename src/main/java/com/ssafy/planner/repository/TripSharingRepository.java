package com.ssafy.planner.repository;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 여행 멤버와 초대(결정 D48, V19). */
@Repository
public class TripSharingRepository {
    private final JdbcTemplate jdbcTemplate;

    TripSharingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 여행 삭제 때 대기 중인 초대를 모두 취소한다. 여행 행을 잠근 트랜잭션에서 부른다. */
    public int cancelPendingInvitations(long tripId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trip_invitations
                SET status = 'CANCELLED', pending_invitee_user_id = NULL, responded_at = ?
                WHERE trip_id = ? AND status = 'PENDING'
                """,
                Timestamp.from(now),
                tripId);
    }
}
