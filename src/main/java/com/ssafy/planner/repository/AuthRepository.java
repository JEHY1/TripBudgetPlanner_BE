package com.ssafy.planner.repository;
import com.ssafy.planner.model.RefreshSession;
import com.ssafy.planner.model.UserAccount;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class AuthRepository {
    private static final RowMapper<UserAccount> USER_MAPPER = (resultSet, rowNumber) ->
            new UserAccount(
                    resultSet.getLong("id"),
                    resultSet.getString("login_id"),
                    resultSet.getString("password_hash"),
                    resultSet.getString("nickname"));

    private static final RowMapper<RefreshSession> SESSION_MAPPER = (resultSet, rowNumber) ->
            new RefreshSession(
                    resultSet.getLong("id"),
                    resultSet.getLong("user_id"),
                    resultSet.getBytes("family_id"),
                    resultSet.getTimestamp("expires_at").toInstant(),
                    Optional.ofNullable(resultSet.getTimestamp("revoked_at"))
                            .map(Timestamp::toInstant)
                            .orElse(null));

    private final JdbcTemplate jdbcTemplate;

    AuthRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public UserAccount createUser(String loginId, String passwordHash, String nickname, Instant now) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, loginId);
            statement.setString(2, passwordHash);
            statement.setString(3, nickname);
            statement.setTimestamp(4, Timestamp.from(now));
            statement.setTimestamp(5, Timestamp.from(now));
            return statement;
        }, keyHolder);
        long id = Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("User insert returned no id."))
                .longValue();
        return new UserAccount(id, loginId, passwordHash, nickname);
    }

    public Optional<UserAccount> findUserByLoginId(String loginId) {
        return queryOne(
                "SELECT id, login_id, password_hash, nickname FROM users WHERE login_id = ?",
                USER_MAPPER,
                loginId);
    }

    public Optional<UserAccount> findUserById(long userId) {
        return queryOne(
                "SELECT id, login_id, password_hash, nickname FROM users WHERE id = ?",
                USER_MAPPER,
                userId);
    }

    public boolean updatePassword(long userId, String currentPasswordHash, String newPasswordHash, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE users
                SET password_hash = ?, updated_at = ?
                WHERE id = ? AND password_hash = ?
                """,
                newPasswordHash,
                Timestamp.from(now),
                userId,
                currentPasswordHash) == 1;
    }

    public boolean updateNickname(long userId, String nickname, Instant now) {
        return jdbcTemplate.update(
                "UPDATE users SET nickname = ?, updated_at = ? WHERE id = ?",
                nickname,
                Timestamp.from(now),
                userId) == 1;
    }

    public Optional<RefreshSession> findRefreshSessionForUpdate(byte[] tokenHash) {
        return queryOne(
                """
                SELECT id, user_id, family_id, expires_at, revoked_at
                FROM refresh_sessions
                WHERE token_hash = ?
                FOR UPDATE
                """,
                SESSION_MAPPER,
                tokenHash);
    }

    public long createRefreshSession(
            long userId,
            byte[] tokenHash,
            byte[] familyId,
            Instant issuedAt,
            Instant expiresAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO refresh_sessions
                        (user_id, token_hash, family_id, issued_at, expires_at, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            statement.setBytes(2, tokenHash);
            statement.setBytes(3, familyId);
            statement.setTimestamp(4, Timestamp.from(issuedAt));
            statement.setTimestamp(5, Timestamp.from(expiresAt));
            statement.setTimestamp(6, Timestamp.from(issuedAt));
            return statement;
        }, keyHolder);
        return Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Refresh session insert returned no id."))
                .longValue();
    }

    public boolean revokeRefreshSession(long sessionId, Instant revokedAt, Long replacedById) {
        return jdbcTemplate.update(
                """
                UPDATE refresh_sessions
                SET revoked_at = ?, replaced_by_id = ?
                WHERE id = ? AND revoked_at IS NULL
                """,
                Timestamp.from(revokedAt),
                replacedById,
                sessionId) == 1;
    }

    public void revokeRefreshFamily(byte[] familyId, Instant revokedAt) {
        jdbcTemplate.update(
                """
                UPDATE refresh_sessions
                SET revoked_at = ?
                WHERE family_id = ? AND revoked_at IS NULL
                """,
                Timestamp.from(revokedAt),
                familyId);
    }

    public void revokeAllUserSessions(long userId, Instant revokedAt) {
        jdbcTemplate.update(
                """
                UPDATE refresh_sessions
                SET revoked_at = ?
                WHERE user_id = ? AND revoked_at IS NULL
                """,
                Timestamp.from(revokedAt),
                userId);
    }

    private <T> Optional<T> queryOne(String sql, RowMapper<T> mapper, Object... args) {
        return jdbcTemplate.query(sql, mapper, args).stream().findFirst();
    }
}
