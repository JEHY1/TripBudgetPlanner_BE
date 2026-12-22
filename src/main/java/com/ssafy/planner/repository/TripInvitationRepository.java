package com.ssafy.planner.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 여행 초대(결정 D48, V19 {@code trip_invitations}). 링크 토큰은 원문을 저장하지 않고 SHA-256만 둔다.
 * 상태를 바꾸는 메서드는 여행 행을 잠근 트랜잭션에서 부른다. 기간이 지난 대기 중 초대는 읽을 때 만료로 보고,
 * 같은 여행에 새로 초대하기 전에 {@link #expireStale}로 정리한다.
 */
@Repository
public class TripInvitationRepository {
    private static final String COLUMNS = """
            i.id, i.trip_id, i.inviter_user_id, i.channel, i.invitee_user_id, i.status, i.expires_at,
            i.accepted_user_id, i.created_at, i.responded_at,
            t.name AS trip_name, t.start_date, t.end_date, t.deleted_at AS trip_deleted_at,
            iu.nickname AS inviter_nickname, eu.nickname AS invitee_nickname, eu.login_id AS invitee_login_id
            """;
    private static final String FROM = """
             FROM trip_invitations i
            JOIN trips t ON t.id = i.trip_id
            LEFT JOIN users iu ON iu.id = i.inviter_user_id
            LEFT JOIN users eu ON eu.id = i.invitee_user_id
            """;

    private static final RowMapper<Invitation> MAPPER = TripInvitationRepository::map;

    private final JdbcTemplate jdbcTemplate;

    TripInvitationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 사용자 행을 공유 잠금으로 잡는다. 여행 행보다 먼저 잡아 회원 탈퇴(사용자 → 여행 순서)와 교착하지 않게 한다. */
    public void lockUsersShared(Collection<Long> userIds) {
        List<Long> ids = userIds.stream().distinct().sorted().toList();
        if (ids.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbcTemplate.queryForList(
                "SELECT id FROM users WHERE id IN (" + placeholders + ") ORDER BY id FOR SHARE", Long.class, ids.toArray());
    }

    /** 기간이 지난 대기 중 초대를 만료로 바꾼다. 같은 사람에게 다시 초대할 수 있게 대기 키도 비운다. */
    public void expireStale(long tripId, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE trip_invitations
                SET status = 'EXPIRED', pending_invitee_user_id = NULL, responded_at = ?
                WHERE trip_id = ? AND status = 'PENDING' AND expires_at <= ?
                """,
                Timestamp.from(now), tripId, Timestamp.from(now));
    }

    public int countPending(long tripId, Instant now) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_invitations WHERE trip_id = ? AND status = 'PENDING' AND expires_at > ?"
                        + " FOR SHARE",
                Integer.class, tripId, Timestamp.from(now));
        return count == null ? 0 : count;
    }

    public Optional<Long> findPendingFor(long tripId, long inviteeId, Instant now) {
        return jdbcTemplate.queryForList(
                """
                SELECT id FROM trip_invitations
                WHERE trip_id = ? AND pending_invitee_user_id = ? AND status = 'PENDING' AND expires_at > ?
                FOR SHARE
                """,
                Long.class, tripId, inviteeId, Timestamp.from(now)).stream().findFirst();
    }

    public long insertUserInvitation(long tripId, long inviterId, long inviteeId, Instant expiresAt, Instant now) {
        return insert(tripId, inviterId, "USER", inviteeId, null, expiresAt, now);
    }

    public long insertLinkInvitation(long tripId, long inviterId, byte[] tokenHash, Instant expiresAt, Instant now) {
        return insert(tripId, inviterId, "LINK", null, tokenHash, expiresAt, now);
    }

    private long insert(
            long tripId, long inviterId, String channel, Long inviteeId, byte[] tokenHash, Instant expiresAt, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO trip_invitations
                        (trip_id, inviter_user_id, channel, invitee_user_id, pending_invitee_user_id, token_hash,
                         status, expires_at, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, tripId);
            statement.setLong(2, inviterId);
            statement.setString(3, channel);
            statement.setObject(4, inviteeId);
            statement.setObject(5, inviteeId);
            statement.setBytes(6, tokenHash);
            statement.setTimestamp(7, Timestamp.from(expiresAt));
            statement.setTimestamp(8, Timestamp.from(now));
            return statement;
        }, keys);
        return Optional.ofNullable(keys.getKey())
                .orElseThrow(() -> new IllegalStateException("Invitation insert returned no id."))
                .longValue();
    }

    public Optional<Invitation> find(long invitationId, boolean lock) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + FROM + " WHERE i.id = ?" + (lock ? " FOR UPDATE OF i" : ""), MAPPER, invitationId)
                .stream().findFirst();
    }

    public Optional<Invitation> findByTokenHash(byte[] tokenHash) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + FROM + " WHERE i.token_hash = ? AND i.channel = 'LINK'", MAPPER, (Object) tokenHash)
                .stream().findFirst();
    }

    /** 대기 중이고 기간이 남은 초대. 최근 순서. */
    public List<Invitation> listPending(long tripId, Instant now) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + FROM
                        + " WHERE i.trip_id = ? AND i.status = 'PENDING' AND i.expires_at > ? ORDER BY i.created_at DESC, i.id DESC",
                MAPPER, tripId, Timestamp.from(now));
    }

    /** 받은 앱 초대 중 대기 중이고 기간이 남았고 여행이 살아 있는 것. 최근 순서. */
    public List<Invitation> listReceived(long inviteeId, Instant now) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + FROM
                        + """
                         WHERE i.invitee_user_id = ? AND i.channel = 'USER' AND i.status = 'PENDING' AND i.expires_at > ?
                          AND t.deleted_at IS NULL
                        ORDER BY i.created_at DESC, i.id DESC
                        """,
                MAPPER, inviteeId, Timestamp.from(now));
    }

    /** 대기 중일 때만 바꾼다. 바뀌었으면 true. */
    public boolean close(long invitationId, String status, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trip_invitations
                SET status = ?, pending_invitee_user_id = NULL, responded_at = ?
                WHERE id = ? AND status = 'PENDING'
                """,
                status, Timestamp.from(now), invitationId) == 1;
    }

    public boolean accept(long invitationId, long userId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trip_invitations
                SET status = 'ACCEPTED', accepted_user_id = ?, pending_invitee_user_id = NULL, responded_at = ?
                WHERE id = ? AND status = 'PENDING'
                """,
                userId, Timestamp.from(now), invitationId) == 1;
    }

    /** 멤버로 넣는다. 여행 행을 잠근 트랜잭션에서 인원을 센 뒤 부른다. */
    public void insertMember(long tripId, long userId, Long invitedBy, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO trip_members (trip_id, user_id, role, invited_by_user_id, joined_at) VALUES (?, ?, 'EDITOR', ?, ?)",
                tripId, userId, invitedBy, Timestamp.from(now));
    }

    /** 멤버 수(만든 사람 제외). 여행 행을 잠근 트랜잭션에서 센다. */
    public int countMembersLocked(long tripId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_members WHERE trip_id = ? FOR SHARE", Integer.class, tripId);
        return count == null ? 0 : count;
    }

    public boolean isMember(long tripId, long userId) {
        return !jdbcTemplate.queryForList(
                "SELECT user_id FROM trip_members WHERE trip_id = ? AND user_id = ? FOR SHARE", Long.class, tripId, userId).isEmpty();
    }

    private static Invitation map(ResultSet rs, int row) throws SQLException {
        return new Invitation(
                rs.getLong("id"),
                rs.getLong("trip_id"),
                nullableLong(rs, "inviter_user_id"),
                rs.getString("channel"),
                nullableLong(rs, "invitee_user_id"),
                rs.getString("status"),
                rs.getTimestamp("expires_at").toInstant(),
                nullableLong(rs, "accepted_user_id"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("trip_name"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                rs.getTimestamp("trip_deleted_at") != null,
                rs.getString("inviter_nickname"),
                rs.getString("invitee_nickname"),
                rs.getString("invitee_login_id"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public record Invitation(
            long id,
            long tripId,
            Long inviterUserId,
            String channel,
            Long inviteeUserId,
            String status,
            Instant expiresAt,
            Long acceptedUserId,
            Instant createdAt,
            String tripName,
            LocalDate startDate,
            LocalDate endDate,
            boolean tripDeleted,
            String inviterNickname,
            String inviteeNickname,
            String inviteeLoginId) {

        /** 보이는 상태: 기간이 지난 대기 중 초대는 EXPIRED, 여행이 삭제됐으면 끝나지 않은 초대는 CANCELLED. */
        public String effectiveStatus(Instant now) {
            if ("PENDING".equals(status)) {
                if (tripDeleted) {
                    return "CANCELLED";
                }
                return expiresAt.isAfter(now) ? "PENDING" : "EXPIRED";
            }
            return status;
        }
    }
}
