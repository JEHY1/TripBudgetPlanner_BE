package com.ssafy.planner.repository;
import com.ssafy.planner.config.AuthProperties;
import com.ssafy.planner.security.SecretDigests;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

@Repository
public class LoginRateLimiter {
    private final JdbcTemplate jdbcTemplate;
    private final SecretDigests digests;
    private final AuthProperties properties;
    private final Duration blockDuration;

    LoginRateLimiter(
            JdbcTemplate jdbcTemplate,
            SecretDigests digests,
            AuthProperties properties,
            @Value("${ssafy.auth.login-block-duration:PT15M}") Duration blockDuration) {
        this.jdbcTemplate = jdbcTemplate;
        this.digests = digests;
        this.properties = properties;
        this.blockDuration = blockDuration;
        if (properties.getLoginMaxAttempts() < 1
                || properties.getLoginWindow().isZero()
                || properties.getLoginWindow().isNegative()
                || blockDuration.isZero()
                || blockDuration.isNegative()) {
            throw new IllegalStateException("Login rate-limit settings must be positive.");
        }
    }

    public Attempt lock(String loginId, String clientAddress, Instant now) {
        byte[] loginHash = digests.rateLimitScopeHash("login", loginId);
        byte[] addressHash = digests.rateLimitScopeHash("address", clientAddress);
        List<byte[]> keys = new ArrayList<>(List.of(loginHash, addressHash));
        keys.sort(Comparator.comparing(key -> java.util.Base64.getEncoder().encodeToString(key)));
        List<Bucket> buckets = new ArrayList<>(keys.size());

        for (byte[] key : keys) {
            jdbcTemplate.update(
                    """
                    INSERT IGNORE INTO auth_login_rate_limits
                        (scope_hash, attempts, window_started_at, updated_at)
                    VALUES (?, 0, ?, ?)
                    """,
                    key,
                    Timestamp.from(now),
                    Timestamp.from(now));
            Bucket bucket = jdbcTemplate.queryForObject(
                    """
                    SELECT attempts, window_started_at, blocked_until
                    FROM auth_login_rate_limits
                    WHERE scope_hash = ?
                    FOR UPDATE
                    """,
                    (resultSet, rowNumber) -> new Bucket(
                            key,
                            resultSet.getInt("attempts"),
                            resultSet.getTimestamp("window_started_at").toInstant(),
                            resultSet.getTimestamp("blocked_until") == null
                                    ? null
                                    : resultSet.getTimestamp("blocked_until").toInstant()),
                    key);
            if (bucket == null) {
                throw new IllegalStateException("Login rate-limit bucket could not be loaded.");
            }
            if (!now.isBefore(bucket.windowStartedAt().plus(properties.getLoginWindow()))) {
                jdbcTemplate.update(
                        """
                        UPDATE auth_login_rate_limits
                        SET attempts = 0, window_started_at = ?, blocked_until = NULL, updated_at = ?
                        WHERE scope_hash = ?
                        """,
                        Timestamp.from(now),
                        Timestamp.from(now),
                        key);
                bucket = new Bucket(key, 0, now, null);
            }
            buckets.add(bucket);
        }

        long retryAfterSeconds = buckets.stream()
                .filter(bucket -> bucket.attempts() >= properties.getLoginMaxAttempts())
                .map(Bucket::blockedUntil)
                .filter(blockedUntil -> blockedUntil != null && blockedUntil.isAfter(now))
                .mapToLong(blockedUntil -> Math.max(1, Duration.between(now, blockedUntil).toSeconds()))
                .max()
                .orElse(0);
        return new Attempt(buckets, loginHash, retryAfterSeconds);
    }

    public void recordFailure(Attempt attempt, Instant now) {
        for (Bucket bucket : attempt.buckets()) {
            int attempts = bucket.attempts() + 1;
            Instant blockedUntil = attempts >= properties.getLoginMaxAttempts()
                    ? now.plus(blockDuration)
                    : bucket.blockedUntil();
            jdbcTemplate.update(
                    """
                    UPDATE auth_login_rate_limits
                    SET attempts = ?, blocked_until = ?, updated_at = ?
                    WHERE scope_hash = ?
                    """,
                    attempts,
                    blockedUntil == null ? null : Timestamp.from(blockedUntil),
                    Timestamp.from(now),
                    bucket.scopeHash());
        }
    }

    public void recordSuccess(Attempt attempt, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE auth_login_rate_limits
                SET attempts = 0, window_started_at = ?, blocked_until = NULL, updated_at = ?
                WHERE scope_hash = ?
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                attempt.loginHash());
    }

    @Scheduled(fixedDelayString = "${ssafy.auth.rate-limit-cleanup-ms:3600000}")
    void removeExpiredBuckets() {
        jdbcTemplate.update(
                "DELETE FROM auth_login_rate_limits WHERE updated_at < ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
    }

    public record Attempt(List<Bucket> buckets, byte[] loginHash, long retryAfterSeconds) {
    }

    record Bucket(byte[] scopeHash, int attempts, Instant windowStartedAt, Instant blockedUntil) {
    }
}
