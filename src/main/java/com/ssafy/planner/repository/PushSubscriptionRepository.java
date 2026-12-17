package com.ssafy.planner.repository;

import com.ssafy.planner.model.PushSubscriptionRecord;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 웹 푸시 구독. endpoint는 `endpoint_hash`(unique)로만 찾는다. */
@Repository
public class PushSubscriptionRepository {
    private static final RowMapper<PushSubscriptionRecord> MAPPER = (rs, row) -> new PushSubscriptionRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant());

    private final JdbcTemplate jdbcTemplate;

    PushSubscriptionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 같은 endpoint 행을 잠그고 읽는다(동시 등록 직렬화). */
    public Optional<PushSubscriptionRecord> lockByEndpointHash(byte[] endpointHash) {
        return jdbcTemplate.query(
                        "SELECT id, user_id, created_at, expires_at FROM push_subscriptions "
                                + "WHERE endpoint_hash = ? FOR UPDATE",
                        MAPPER,
                        (Object) endpointHash)
                .stream()
                .findFirst();
    }

    public long insert(
            long userId,
            byte[] endpointHash,
            byte[] endpointEnc,
            byte[] p256dhEnc,
            byte[] authEnc,
            Instant expiresAt,
            Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO push_subscriptions
                        (user_id, endpoint_hash, endpoint_enc, p256dh_enc, auth_enc, expires_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            statement.setBytes(2, endpointHash);
            statement.setBytes(3, endpointEnc);
            statement.setBytes(4, p256dhEnc);
            statement.setBytes(5, authEnc);
            statement.setTimestamp(6, expiresAt == null ? null : Timestamp.from(expiresAt));
            statement.setTimestamp(7, Timestamp.from(now));
            statement.setTimestamp(8, Timestamp.from(now));
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    /** 같은 브라우저 구독을 다시 등록했다. 키·만료를 갱신하고, 다른 사용자 행이면 지금 사용자로 옮긴다. */
    public void refresh(long id, long userId, byte[] p256dhEnc, byte[] authEnc, Instant expiresAt, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE push_subscriptions
                SET user_id = ?, p256dh_enc = ?, auth_enc = ?, expires_at = ?, updated_at = ?
                WHERE id = ?
                """,
                userId,
                p256dhEnc,
                authEnc,
                expiresAt == null ? null : Timestamp.from(expiresAt),
                Timestamp.from(now),
                id);
    }

    public Optional<PushSubscriptionRecord> find(long id) {
        return jdbcTemplate.query(
                        "SELECT id, user_id, created_at, expires_at FROM push_subscriptions WHERE id = ?", MAPPER, id)
                .stream()
                .findFirst();
    }

    /** 사용자 소유 구독만 지운다. 지운 행 수. */
    public int deleteOwned(long userId, long id) {
        return jdbcTemplate.update("DELETE FROM push_subscriptions WHERE id = ? AND user_id = ?", id, userId);
    }

    public int delete(long id) {
        return jdbcTemplate.update("DELETE FROM push_subscriptions WHERE id = ?", id);
    }

    /** 브라우저가 알려 준 만료 시각이 지난 구독을 지운다. */
    public int deleteExpired(long userId, Instant now) {
        return jdbcTemplate.update(
                "DELETE FROM push_subscriptions WHERE user_id = ? AND expires_at IS NOT NULL AND expires_at <= ?",
                userId,
                Timestamp.from(now));
    }

    public void markSuccess(long id, Instant now) {
        jdbcTemplate.update(
                "UPDATE push_subscriptions SET last_success_at = ? WHERE id = ?", Timestamp.from(now), id);
    }
}
