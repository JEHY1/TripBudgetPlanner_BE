package com.ssafy.planner.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 여행 멤버와 초대(결정 D48, V19). 만든 사람은 {@code trips.user_id}에만 있고 {@code trip_members}에는 없다. */
@Repository
public class TripSharingRepository {
    private final JdbcTemplate jdbcTemplate;

    TripSharingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 여행 삭제 때 대기 중인 초대를 모두 취소한다. 여행 행을 잠근 트랜잭션에서 부른다.
     * 여행 번호만으로 UPDATE하면 REPEATABLE READ에서 색인 끝의 간격까지 잠가 다른 여행의 초대 INSERT와 교착한다
     * (데이터 모델 4장의 규칙). 잠금 없이 찾은 행을 기본 키로 고친다. 이 읽기가 방금 만든 초대를 놓쳐도, 삭제된 여행의
     * 대기 초대는 취소로 보이고 수락할 수 없으므로(410) 결과는 같다.
     */
    public int cancelPendingInvitations(long tripId, Instant now) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM trip_invitations WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId);
        int cancelled = 0;
        for (long id : ids) {
            cancelled += jdbcTemplate.update(
                    """
                    UPDATE trip_invitations
                    SET status = 'CANCELLED', pending_invitee_user_id = NULL, responded_at = ?
                    WHERE id = ? AND status = 'PENDING'
                    """,
                    Timestamp.from(now),
                    id);
        }
        return cancelled;
    }

    /** 만든 사람, 그다음 참여한 순서(같으면 사용자 ID 순서). 만든 사람의 joinedAt은 여행을 만든 시각이다. */
    public List<Member> listMembers(long tripId) {
        return jdbcTemplate.query(
                """
                SELECT u.id, u.nickname, u.login_id, 'OWNER' AS role, t.created_at AS joined_at, 0 AS ord
                FROM trips t JOIN users u ON u.id = t.user_id
                WHERE t.id = ?
                UNION ALL
                SELECT u.id, u.nickname, u.login_id, m.role, m.joined_at, 1 AS ord
                FROM trip_members m JOIN users u ON u.id = m.user_id
                WHERE m.trip_id = ?
                ORDER BY ord, joined_at, id
                """,
                (rs, row) -> new Member(
                        rs.getLong("id"),
                        rs.getString("nickname"),
                        rs.getString("login_id"),
                        rs.getString("role"),
                        rs.getTimestamp("joined_at").toInstant()),
                tripId,
                tripId);
    }

    /** 여행 알림을 받을 사람. 만든 사람, 그다음 참여한 순서. */
    public List<Long> recipients(long tripId) {
        return jdbcTemplate.queryForList(
                """
                SELECT user_id FROM (
                    SELECT t.user_id, 0 AS ord, t.created_at AS joined_at FROM trips t WHERE t.id = ?
                    UNION ALL
                    SELECT m.user_id, 1 AS ord, m.joined_at FROM trip_members m WHERE m.trip_id = ?
                ) r
                ORDER BY ord, joined_at, user_id
                """,
                Long.class,
                tripId,
                tripId);
    }

    /** 여행 응답에 붙는 만든 사람과 인원(만든 사람 포함). 여행 ID마다 하나. */
    public Map<Long, TripSummary> summaries(Collection<Long> tripIds) {
        if (tripIds.isEmpty()) {
            return Collections.emptyMap();
        }
        String placeholders = String.join(",", Collections.nCopies(tripIds.size(), "?"));
        Map<Long, TripSummary> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT t.id, u.id AS owner_id, u.nickname, u.login_id,"
                        + " (SELECT COUNT(*) FROM trip_members m WHERE m.trip_id = t.id) AS members"
                        + " FROM trips t JOIN users u ON u.id = t.user_id WHERE t.id IN (" + placeholders + ")",
                rs -> {
                    result.put(rs.getLong("id"), new TripSummary(
                            rs.getLong("owner_id"),
                            rs.getString("nickname"),
                            rs.getString("login_id"),
                            1 + rs.getInt("members")));
                },
                tripIds.toArray());
        return result;
    }

    /**
     * 여행마다 그 여행에서 보이는 사람: 만든 사람, 멤버, 삭제하지 않은 지출을 기록한 사람, 삭제하지 않은 영수증을 올린 사람
     * (나간 사람 포함, 탈퇴한 사람 제외).
     */
    public Map<Long, Map<Long, Profile>> people(Collection<Long> tripIds) {
        if (tripIds.isEmpty()) {
            return Collections.emptyMap();
        }
        String placeholders = String.join(",", Collections.nCopies(tripIds.size(), "?"));
        List<Object> args = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            args.addAll(tripIds);
        }
        Map<Long, Map<Long, Profile>> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT x.trip_id, u.id, u.nickname, u.login_id FROM ("
                        + " SELECT id AS trip_id, user_id FROM trips WHERE id IN (" + placeholders + ")"
                        + " UNION SELECT trip_id, user_id FROM trip_members WHERE trip_id IN (" + placeholders + ")"
                        + " UNION SELECT trip_id, recorded_by_user_id FROM expenses WHERE trip_id IN (" + placeholders + ")"
                        + " AND recorded_by_user_id IS NOT NULL AND deleted_at IS NULL"
                        + " UNION SELECT trip_id, user_id FROM receipts WHERE trip_id IN (" + placeholders + ")"
                        + " AND deleted_at IS NULL"
                        + ") x JOIN users u ON u.id = x.user_id",
                rs -> {
                    result.computeIfAbsent(rs.getLong("trip_id"), id -> new HashMap<>())
                            .put(rs.getLong("id"), new Profile(rs.getString("nickname"), rs.getString("login_id")));
                },
                args.toArray());
        return result;
    }

    /** 사용자 ID마다 닉네임과 아이디. 탈퇴한 사용자는 빠진다. */
    public Map<Long, Profile> profiles(Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        String placeholders = String.join(",", Collections.nCopies(userIds.size(), "?"));
        Map<Long, Profile> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, nickname, login_id FROM users WHERE id IN (" + placeholders + ")",
                rs -> {
                    result.put(rs.getLong("id"), new Profile(rs.getString("nickname"), rs.getString("login_id")));
                },
                userIds.toArray());
        return result;
    }

    /** 멤버 수(만든 사람 제외). 여행 행을 잠근 트랜잭션에서 세면 동시 수락과 겹치지 않는다. */
    public int countMembers(long tripId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_members WHERE trip_id = ?", Integer.class, tripId);
        return count == null ? 0 : count;
    }

    /** 만료되지 않은 대기 중 초대 수(앱, 링크). */
    public int countPendingInvitations(long tripId, Instant now) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_invitations WHERE trip_id = ? AND status = 'PENDING' AND expires_at > ?",
                Integer.class,
                tripId,
                Timestamp.from(now));
        return count == null ? 0 : count;
    }

    /** 멤버를 뺀다. 지웠으면 true. 여행 행을 잠근 트랜잭션에서 부른다. */
    public boolean deleteMember(long tripId, long userId) {
        return jdbcTemplate.update("DELETE FROM trip_members WHERE trip_id = ? AND user_id = ?", tripId, userId) == 1;
    }

    /**
     * 나가거나 내보내진 사람의 그 여행 개인 자료를 지운다(결정 D48): 그 여행 알림(푸시 대기 포함)과 확정하지 않은 영수증.
     * 영수증 사진은 저장소 삭제 대기열에 넣는다. 지출, 장소, 확정한 영수증은 여행에 남는다. 챗봇 대화는
     * {@link ChatRepository#deleteUserTripConversations}가 지운다.
     */
    public void deletePersonalTripRows(long tripId, long userId, Instant now) {
        jdbcTemplate.update(
                """
                DELETE d FROM notification_deliveries d
                JOIN notifications n ON n.id = d.notification_id
                WHERE n.trip_id = ? AND n.user_id = ?
                """,
                tripId,
                userId);
        jdbcTemplate.update("DELETE FROM notifications WHERE trip_id = ? AND user_id = ?", tripId, userId);
        jdbcTemplate.update(
                """
                INSERT INTO receipt_image_deletions (storage_key, next_attempt_at)
                SELECT r.storage_key, ? FROM receipts r
                WHERE r.trip_id = ? AND r.user_id = ? AND r.status <> 'CONFIRMED' AND r.image_deleted_at IS NULL
                ON DUPLICATE KEY UPDATE next_attempt_at = VALUES(next_attempt_at)
                """,
                Timestamp.from(now),
                tripId,
                userId);
        jdbcTemplate.update(
                "DELETE FROM receipts WHERE trip_id = ? AND user_id = ? AND status <> 'CONFIRMED'",
                tripId,
                userId);
    }

    public record Member(long userId, String nickname, String loginId, String role, Instant joinedAt) {
    }

    public record TripSummary(long ownerId, String ownerNickname, String ownerLoginId, int memberCount) {
    }

    public record Profile(String nickname, String loginId) {
    }
}
