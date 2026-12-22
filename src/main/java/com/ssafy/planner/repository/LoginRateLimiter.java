package com.ssafy.planner.repository;
import com.ssafy.planner.config.AuthProperties;
import com.ssafy.planner.security.SecretDigests;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

/**
 * DB 기반 rate limit 버킷(`auth_login_rate_limits`). 여러 인스턴스가 같은 DB 행을 잠그므로 인스턴스 수와
 * 관계없이 한도가 공유된다. 로그인 실패 제한({@link #lock})과 일반 고정 창 제한({@link #consume})이 같은 테이블을
 * 쓰며, scope 이름이 해시 입력에 들어가 서로 섞이지 않는다.
 */
@Repository
public class LoginRateLimiter {
    private static final String SELECT_BUCKET =
            "SELECT attempts, window_started_at, blocked_until FROM auth_login_rate_limits WHERE scope_hash = ?";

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
        if (properties.getLoginIpMaxAttempts() <= properties.getLoginMaxAttempts()) {
            throw new IllegalStateException(
                    "AUTH_LOGIN_IP_MAX_ATTEMPTS must be greater than AUTH_LOGIN_MAX_ATTEMPTS.");
        }
    }

    /**
     * 로그인 시도 전에 한도를 확인한다. 아이디 버킷과 IP 버킷은 한도가 다르며 따로 센다(결정 D25).
     *
     * <p>아이디 버킷은 트랜잭션이 끝날 때까지 잠가 동시 시도로 한도를 넘지 못하게 한다. IP 버킷은 여기서 잠그지 않고
     * 읽기만 한다. 비밀번호 검사(BCrypt) 동안 IP 행을 잠그면 같은 IP의 모든 로그인이 한 줄로 서기 때문이다.
     * 그래서 동시에 진행 중인 요청 수만큼 IP 한도를 조금 넘을 수 있지만 실패는 빠짐없이 센다.
     */
    public Attempt lock(String loginId, String clientAddress, Instant now) {
        byte[] addressHash = digests.rateLimitScopeHash("address", clientAddress);
        long addressRetryAfter = jdbcTemplate.query(SELECT_BUCKET, bucketMapper(addressHash), addressHash).stream()
                .mapToLong(bucket -> retryAfterSeconds(bucket, properties.getLoginIpMaxAttempts(), now))
                .findFirst()
                .orElse(0);
        if (addressRetryAfter > 0) {
            return new Attempt(null, addressHash, addressRetryAfter);
        }
        Bucket login = lockBucket(digests.rateLimitScopeHash("login", loginId), now);
        return new Attempt(login, addressHash, retryAfterSeconds(login, properties.getLoginMaxAttempts(), now));
    }

    /** 아이디와 IP 버킷에 실패를 한 번씩 더한다. IP 행은 여기서 잠가 커밋까지만 잡는다(항상 아이디 → IP 순서). */
    public void recordFailure(Attempt attempt, Instant now) {
        addFailure(attempt.login(), properties.getLoginMaxAttempts(), now);
        addFailure(lockBucket(attempt.addressHash(), now), properties.getLoginIpMaxAttempts(), now);
    }

    /** 성공하면 아이디 버킷만 비운다. IP 버킷까지 비우면 공격자가 자기 계정 로그인으로 IP 한도를 되돌릴 수 있다. */
    public void recordSuccess(Attempt attempt, Instant now) {
        resetBucket(attempt.login().scopeHash(), now);
    }

    /** 탈퇴한 계정의 아이디 버킷을 지운다. IP 버킷은 다른 사용자와 함께 쓰므로 그대로 둔다. */
    public void forgetLogin(String loginId) {
        forget("login", loginId);
    }

    public void forget(String scope, String value) {
        jdbcTemplate.update(
                "DELETE FROM auth_login_rate_limits WHERE scope_hash = ?",
                (Object) digests.rateLimitScopeHash(scope, value));
    }

    private Bucket lockBucket(byte[] key, Instant now) {
        // INSERT IGNORE는 기존 행에 공유 잠금을 걸어 뒤따르는 FOR UPDATE끼리 교착할 수 있다.
        // ON DUPLICATE KEY UPDATE는 처음부터 배타 잠금을 잡는다.
        jdbcTemplate.update(
                """
                INSERT INTO auth_login_rate_limits (scope_hash, attempts, window_started_at, updated_at)
                VALUES (?, 0, ?, ?)
                ON DUPLICATE KEY UPDATE attempts = attempts
                """,
                key,
                Timestamp.from(now),
                Timestamp.from(now));
        Bucket bucket = jdbcTemplate.queryForObject(SELECT_BUCKET + " FOR UPDATE", bucketMapper(key), key);
        if (bucket == null) {
            throw new IllegalStateException("Login rate-limit bucket could not be loaded.");
        }
        boolean windowOver = !now.isBefore(bucket.windowStartedAt().plus(properties.getLoginWindow()));
        boolean blocked = bucket.blockedUntil() != null && bucket.blockedUntil().isAfter(now);
        // 차단 중에는 창이 끝나도 비우지 않는다(안내한 Retry-After보다 일찍 풀리지 않게).
        if (windowOver && !blocked) {
            resetBucket(key, now);
            return new Bucket(key, 0, now, null);
        }
        return bucket;
    }

    private void resetBucket(byte[] key, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE auth_login_rate_limits
                SET attempts = 0, window_started_at = ?, blocked_until = NULL, updated_at = ?
                WHERE scope_hash = ?
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                key);
    }

    private void addFailure(Bucket bucket, int maxAttempts, Instant now) {
        int attempts = bucket.attempts() + 1;
        Instant blockedUntil = attempts >= maxAttempts ? now.plus(blockDuration) : bucket.blockedUntil();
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

    private static long retryAfterSeconds(Bucket bucket, int maxAttempts, Instant now) {
        if (bucket.attempts() < maxAttempts || bucket.blockedUntil() == null || !bucket.blockedUntil().isAfter(now)) {
            return 0;
        }
        return Math.max(1, Duration.between(now, bucket.blockedUntil()).toSeconds());
    }

    private static RowMapper<Bucket> bucketMapper(byte[] key) {
        return (resultSet, rowNumber) -> new Bucket(
                key,
                resultSet.getInt("attempts"),
                resultSet.getTimestamp("window_started_at").toInstant(),
                resultSet.getTimestamp("blocked_until") == null
                        ? null
                        : resultSet.getTimestamp("blocked_until").toInstant());
    }

    /**
     * 고정 창(fixed window) 요청 제한. 창 안에서 {@code maxRequests}번까지 허용하고 그 뒤에는 창이 끝날 때까지 거부한다.
     * 거부된 요청은 횟수에 더하지 않는다. 호출자의 트랜잭션 안에서 버킷 행을 잠그고 갱신하므로, 호출자는
     * 이후 작업의 성공 여부와 관계없이 이 갱신이 커밋되도록 별도 트랜잭션에서 호출한다.
     *
     * @return 허용이면 0, 거부면 창이 끝날 때까지 남은 초(올림, 최소 1)
     */
    public long consume(String scope, String value, int maxRequests, Duration window, Instant now) {
        if (maxRequests < 1 || window.isZero() || window.isNegative()) {
            throw new IllegalStateException("Rate-limit settings must be positive.");
        }
        byte[] key = digests.rateLimitScopeHash(scope, value);
        // lockBucket과 같은 이유로 INSERT IGNORE를 쓰지 않는다. 같은 사용자의 동시 요청이 교착한다.
        jdbcTemplate.update(
                """
                INSERT INTO auth_login_rate_limits
                    (scope_hash, attempts, window_started_at, updated_at)
                VALUES (?, 0, ?, ?)
                ON DUPLICATE KEY UPDATE attempts = attempts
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
                        null),
                key);
        if (bucket == null) {
            throw new IllegalStateException("Rate-limit bucket could not be loaded.");
        }
        Instant windowEnd = bucket.windowStartedAt().plus(window);
        if (!now.isBefore(windowEnd)) {
            jdbcTemplate.update(
                    """
                    UPDATE auth_login_rate_limits
                    SET attempts = 1, window_started_at = ?, blocked_until = NULL, updated_at = ?
                    WHERE scope_hash = ?
                    """,
                    Timestamp.from(now),
                    Timestamp.from(now),
                    key);
            return 0;
        }
        if (bucket.attempts() >= maxRequests) {
            long millis = Duration.between(now, windowEnd).toMillis();
            return Math.max(1, (millis + 999) / 1000);
        }
        int attempts = bucket.attempts() + 1;
        jdbcTemplate.update(
                """
                UPDATE auth_login_rate_limits
                SET attempts = ?, blocked_until = ?, updated_at = ?
                WHERE scope_hash = ?
                """,
                attempts,
                attempts >= maxRequests ? Timestamp.from(windowEnd) : null,
                Timestamp.from(now),
                key);
        return 0;
    }

    @Scheduled(fixedDelayString = "${ssafy.auth.rate-limit-cleanup-ms:3600000}")
    void removeExpiredBuckets() {
        jdbcTemplate.update(
                "DELETE FROM auth_login_rate_limits WHERE updated_at < ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
    }

    /** `login`은 IP 한도에 먼저 걸리면 null이다(그때는 아이디 버킷을 만들지 않는다). */
    public record Attempt(Bucket login, byte[] addressHash, long retryAfterSeconds) {
    }

    record Bucket(byte[] scopeHash, int attempts, Instant windowStartedAt, Instant blockedUntil) {
    }
}
