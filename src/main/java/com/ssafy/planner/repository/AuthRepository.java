package com.ssafy.planner.repository;
import com.ssafy.planner.model.RefreshSession;
import com.ssafy.planner.model.UserAccount;

import java.nio.ByteBuffer;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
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
                    resultSet.getString("nickname"),
                    resultSet.getTimestamp("tutorial_completed_at") != null);

    private static final RowMapper<RefreshSession> SESSION_MAPPER = (resultSet, rowNumber) ->
            new RefreshSession(
                    resultSet.getLong("id"),
                    resultSet.getLong("user_id"),
                    toUuid(resultSet.getBytes("family_id")),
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
        return new UserAccount(id, loginId, passwordHash, nickname, false);
    }

    public Optional<UserAccount> findUserByLoginId(String loginId) {
        return queryOne(
                "SELECT id, login_id, password_hash, nickname, tutorial_completed_at FROM users WHERE login_id = ?",
                USER_MAPPER,
                loginId);
    }

    /**
     * `users.login_id` 비교 규칙(utf8mb4_unicode_ci)으로 같은 아이디면 같은 값을 준다. 대소문자·악센트·전각 표기를 바꿔
     * 같은 계정의 아이디 한도를 새로 얻지 못하게 한다. 계정을 조회하지 않으므로 존재 여부와 관계없다.
     */
    public String loginIdCollationKey(String loginId) {
        String weights = jdbcTemplate.queryForObject(
                "SELECT HEX(WEIGHT_STRING(CONVERT(? USING utf8mb4) COLLATE utf8mb4_unicode_ci))",
                String.class,
                loginId);
        // 0209는 공백의 가중치. 이 콜레이션은 비교할 때 끝 공백을 무시한다(PAD SPACE).
        return weights == null ? loginId : weights.replaceAll("(0209)+$", "");
    }

    public Optional<UserAccount> findUserById(long userId) {
        return queryOne(
                "SELECT id, login_id, password_hash, nickname, tutorial_completed_at FROM users WHERE id = ?",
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

    /** 처음 끝낸 시각을 유지한다(결정 D49). 프로필 수정이 아니므로 updated_at은 바꾸지 않는다. 사용자가 없으면 false. */
    public boolean completeTutorial(long userId, Instant now) {
        return jdbcTemplate.update(
                "UPDATE users SET tutorial_completed_at = COALESCE(tutorial_completed_at, ?) WHERE id = ?",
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

    /**
     * family의 마지막 행. 회전은 새 행을 넣고 이전 행을 폐기하므로 family가 살아 있으면 마지막 행만 살아 있다.
     * `idx_refresh_sessions_family`를 뒤에서 한 건만 읽어 회전 이력 길이와 관계없이 비용이 같다.
     */
    public Optional<RefreshSession> findLatestSessionInFamily(UUID familyId) {
        return queryOne(
                """
                SELECT id, user_id, family_id, expires_at, revoked_at
                FROM refresh_sessions
                WHERE family_id = ?
                ORDER BY id DESC
                LIMIT 1
                """,
                SESSION_MAPPER,
                toBytes(familyId));
    }

    public long createRefreshSession(
            long userId,
            byte[] tokenHash,
            UUID familyId,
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
            statement.setBytes(3, toBytes(familyId));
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

    public void revokeRefreshFamily(UUID familyId, Instant revokedAt) {
        jdbcTemplate.update(
                """
                UPDATE refresh_sessions
                SET revoked_at = ?
                WHERE family_id = ? AND revoked_at IS NULL
                """,
                Timestamp.from(revokedAt),
                toBytes(familyId));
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

    private static byte[] toBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    private static UUID toUuid(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private <T> Optional<T> queryOne(String sql, RowMapper<T> mapper, Object... args) {
        return jdbcTemplate.query(sql, mapper, args).stream().findFirst();
    }
}
