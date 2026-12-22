package com.ssafy.planner.repository;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.service.TripIdempotencyCrypto;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class TripIdempotencyStore {
    private static final Duration REPLAY_TTL = Duration.ofDays(90);
    private static final String KEY_PATTERN =
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$";
    private static final RowMapper<StoredOperation> OPERATION_MAPPER = (rs, row) -> new StoredOperation(
            rs.getBytes("request_fingerprint"),
            rs.getString("state"),
            rs.getObject("response_status", Integer.class),
            rs.getBytes("response_envelope_encrypted"),
            rs.getTimestamp("response_expires_at") == null
                    ? null
                    : rs.getTimestamp("response_expires_at").toInstant(),
            rs.getString("resource_type"),
            rs.getString("resource_id"));

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TripIdempotencyCrypto crypto;
    private final TransactionTemplate transactions;
    private final TransactionTemplate readCommittedTransactions;
    private final Clock clock;

    TripIdempotencyStore(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            TripIdempotencyCrypto crypto,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.crypto = crypto;
        this.transactions = new TransactionTemplate(transactionManager);
        this.readCommittedTransactions = new TransactionTemplate(transactionManager);
        this.readCommittedTransactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
    }

    public ResponseEntity<?> execute(
            long userId,
            String scope,
            String rawKey,
            Object request,
            String requestPath,
            Supplier<ResponseEntity<?>> operation) {
        return execute(userId, scope, rawKey, request, requestPath, false, operation);
    }

    /**
     * {@code readCommitted}면 트랜잭션을 READ COMMITTED로 연다(여행 공유, 결정 D48). 이 메서드는 트랜잭션 하나만 열고
     * 커넥션 하나만 쓴다. {@code operation}이 ApiException이 아닌 예외를 던지면 예약 행까지 롤백되어 같은 키로 다시
     * 보낼 수 있다.
     */
    public ResponseEntity<?> execute(
            long userId,
            String scope,
            String rawKey,
            Object request,
            String requestPath,
            boolean readCommitted,
            Supplier<ResponseEntity<?>> operation) {
        String key = normalizeKey(rawKey);
        String canonicalRequest;
        try {
            canonicalRequest = objectMapper.writeValueAsString(request);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Idempotency request could not be fingerprinted.", exception);
        }
        byte[] keyDigest = crypto.digest("key:" + key);
        byte[] fingerprint = crypto.digest("POST\n" + scope + "\n" + canonicalRequest);
        return (readCommitted ? readCommittedTransactions : transactions).execute(status -> {
                Instant now = clock.instant();
                boolean reserved;
                try {
                    jdbcTemplate.update(
                            """
                            INSERT INTO idempotency_operations
                                (user_id, operation_scope, key_digest, request_fingerprint, state, created_at)
                            VALUES (?, ?, ?, ?, 'IN_PROGRESS', ?)
                            """,
                            userId,
                            scope,
                            keyDigest,
                            fingerprint,
                            Timestamp.from(now));
                    reserved = true;
                } catch (DuplicateKeyException duplicate) {
                    reserved = false;
                }

                if (!reserved) {
                    return replay(userId, scope, keyDigest, fingerprint, now);
                }

                ResponseEntity<?> response;
                try {
                    response = operation.get();
                } catch (ApiException exception) {
                    ProblemResponse problem = ProblemResponse.of(
                            exception.status().value(),
                            exception.title(),
                            exception.getMessage(),
                            requestPath,
                            exception.code(),
                            exception.extensions());
                    response = ResponseEntity.status(exception.status())
                            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                            .body(problem);
                }
                storeResponse(userId, scope, keyDigest, response, now);
                return response;
            });
    }

    /**
     * 키 앞뒤 공백만 제거하고 소문자 UUID v4인지 확인한다.
     * 누락은 400 IDEMPOTENCY_KEY_REQUIRED, 형식 오류는 400 IDEMPOTENCY_KEY_INVALID.
     */
    public static String normalizeKey(String rawKey) {
        String key = rawKey == null ? "" : rawKey.trim();
        if (key.isEmpty()) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key 헤더가 필요합니다.");
        }
        if (!key.matches(KEY_PATTERN)) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_INVALID", "Idempotency-Key는 소문자 UUID v4여야 합니다.");
        }
        return key;
    }

    /**
     * 상태 조회용. 인증 사용자 소유의 (scope, key) 기록만 찾는다. 다른 사용자의 기록은 없는 것과 같다.
     * {@code key}는 {@link #normalizeKey(String)}를 거친 값이어야 한다.
     */
    public java.util.Optional<OperationSnapshot> find(long userId, String scope, String key) {
        return jdbcTemplate.query(
                        """
                        SELECT state, resource_type, resource_id, completed_at, response_expires_at,
                               response_envelope_encrypted IS NOT NULL AS has_envelope
                        FROM idempotency_operations
                        WHERE user_id = ? AND operation_scope = ? AND key_digest = ?
                        """,
                        (rs, row) -> new OperationSnapshot(
                                rs.getString("state"),
                                rs.getString("resource_type"),
                                rs.getString("resource_id"),
                                rs.getTimestamp("completed_at") == null
                                        ? null
                                        : rs.getTimestamp("completed_at").toInstant(),
                                rs.getTimestamp("response_expires_at") == null
                                        ? null
                                        : rs.getTimestamp("response_expires_at").toInstant(),
                                rs.getBoolean("has_envelope")),
                        userId,
                        scope,
                        crypto.digest("key:" + key))
                .stream()
                .findFirst();
    }

    /** 조회 API가 쓰는 멱등성 기록 요약. 응답 원문(envelope)은 꺼내지 않는다. */
    public record OperationSnapshot(
            String state,
            String resourceType,
            String resourceId,
            Instant completedAt,
            Instant responseExpiresAt,
            boolean hasResponseEnvelope) {
        /** 원 응답을 같은 POST 재전송으로 replay할 수 있는지. */
        public boolean replayAvailable(Instant now) {
            return hasResponseEnvelope && responseExpiresAt != null && responseExpiresAt.isAfter(now);
        }
    }

    @Scheduled(cron = "0 20 3 * * *", zone = "Asia/Seoul")
    void expireStoredResponses() {
        Instant now = clock.instant();
        jdbcTemplate.update(
                """
                UPDATE idempotency_operations
                SET response_envelope_encrypted = NULL
                WHERE response_expires_at <= ? AND response_envelope_encrypted IS NOT NULL
                """,
                Timestamp.from(now));
        jdbcTemplate.update(
                """
                DELETE FROM idempotency_operations
                WHERE tombstone_expires_at <= ? AND resource_id IS NULL
                """,
                Timestamp.from(now));
    }

    private ResponseEntity<?> replay(
            long userId,
            String scope,
            byte[] keyDigest,
            byte[] fingerprint,
            Instant now) {
        // 중복 INSERT가 이미 공유 잠금을 잡았다. FOR UPDATE로 올리면 같은 키의 요청 둘 이상이 서로 기다려 교착한다.
        StoredOperation stored = jdbcTemplate.query(
                        """
                        SELECT request_fingerprint, state, response_status,
                               response_envelope_encrypted, response_expires_at,
                               resource_type, resource_id
                        FROM idempotency_operations
                        WHERE user_id = ? AND operation_scope = ? AND key_digest = ?
                        FOR SHARE
                        """,
                        OPERATION_MAPPER,
                        userId,
                        scope,
                        keyDigest)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.conflict(
                        "IDEMPOTENCY_IN_PROGRESS", "요청 처리 결과를 확인할 수 없습니다. 같은 키로 다시 시도해 주세요."));
        if (!java.security.MessageDigest.isEqual(stored.fingerprint(), fingerprint)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "같은 키로 다른 요청을 보낼 수 없습니다.");
        }
        if ("IN_PROGRESS".equals(stored.state())) {
            throw ApiException.conflict("IDEMPOTENCY_IN_PROGRESS", "같은 요청이 처리 중입니다.");
        }
        if (stored.responseEnvelope() == null
                || stored.responseExpiresAt() == null
                || !stored.responseExpiresAt().isAfter(now)) {
            jdbcTemplate.update(
                    """
                    UPDATE idempotency_operations
                    SET response_envelope_encrypted = NULL
                    WHERE user_id = ? AND operation_scope = ? AND key_digest = ?
                    """,
                    userId,
                    scope,
                    keyDigest);
            throw ApiException.idempotencyResultExpired(
                    stored.resourceId(),
                    resourceLocation(scope, stored.resourceType(), stored.resourceId()));
        }
        return decodeResponse(stored.responseStatus(), crypto.decrypt(stored.responseEnvelope()), true);
    }

    private void storeResponse(
            long userId,
            String scope,
            byte[] keyDigest,
            ResponseEntity<?> response,
            Instant now) {
        JsonNode body = response.getBody() == null ? null : objectMapper.valueToTree(response.getBody());
        Map<String, String> headers = new LinkedHashMap<>();
        copyHeader(response, headers, HttpHeaders.LOCATION);
        copyHeader(response, headers, HttpHeaders.ETAG);
        copyHeader(response, headers, HttpHeaders.RETRY_AFTER);
        byte[] envelope;
        try {
            envelope = objectMapper.writeValueAsBytes(new StoredResponse(
                    headers,
                    response.getHeaders().getContentType() == null
                            ? MediaType.APPLICATION_JSON_VALUE
                            : response.getHeaders().getContentType().toString(),
                    body));
        } catch (JacksonException exception) {
            throw new IllegalStateException("Idempotency response could not be serialized.", exception);
        }
        boolean success = response.getStatusCode().is2xxSuccessful();
        String resourceType = null;
        String resourceId = null;
        if (success && body != null) {
            resourceType = resourceTypeOf(scope);
            JsonNode resource = "expense".equals(resourceType) && body.has("expense") ? body.get("expense") : body;
            if (resourceType != null && resource.hasNonNull("id")) {
                resourceId = resource.get("id").asString();
            } else {
                resourceType = null;
            }
        }
        Instant completedAt = clock.instant();
        jdbcTemplate.update(
                """
                UPDATE idempotency_operations
                SET state = ?, response_status = ?, response_envelope_encrypted = ?,
                    resource_type = ?, resource_id = ?, completed_at = ?,
                    response_expires_at = ?, tombstone_expires_at = ?, last_error_code = ?
                WHERE user_id = ? AND operation_scope = ? AND key_digest = ?
                """,
                success ? "SUCCEEDED" : "FAILED",
                response.getStatusCode().value(),
                crypto.encrypt(envelope),
                resourceType,
                resourceId,
                Timestamp.from(completedAt),
                Timestamp.from(completedAt.plus(REPLAY_TTL)),
                success ? null : Timestamp.from(completedAt.plus(Duration.ofDays(365))),
                response.getBody() instanceof ProblemResponse problem ? problem.code() : null,
                userId,
                scope,
                keyDigest);
    }

    private ResponseEntity<?> decodeResponse(int status, byte[] payload, boolean replayed) {
        try {
            StoredResponse stored = objectMapper.readValue(payload, StoredResponse.class);
            HttpHeaders headers = new HttpHeaders();
            if (stored.headers() != null) {
                stored.headers().forEach(headers::set);
            }
            if (stored.contentType() != null) {
                headers.setContentType(MediaType.parseMediaType(stored.contentType()));
            }
            if (replayed) {
                headers.set("Idempotency-Replayed", "true");
            }
            return ResponseEntity.status(status).headers(headers).body(stored.body());
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new IllegalStateException("Stored idempotency response is invalid.", exception);
        }
    }

    private static void copyHeader(ResponseEntity<?> response, Map<String, String> target, String name) {
        String value = response.getHeaders().getFirst(name);
        if (value != null) {
            target.put(name, value);
        }
    }

    private record StoredOperation(
            byte[] fingerprint,
            String state,
            Integer responseStatus,
            byte[] responseEnvelope,
            Instant responseExpiresAt,
            String resourceType,
            String resourceId) {
    }

    /** 멱등성 범위(operation scope)의 결과 리소스 종류. 알 수 없으면 null. */
    static String resourceTypeOf(String scope) {
        if (scope.startsWith("trip.create:")) {
            return "trip";
        }
        if (scope.startsWith("trip.place.add:")) {
            return "trip_place";
        }
        if (scope.startsWith("expense.create:") || scope.startsWith("receipt.confirm:")) {
            return "expense";
        }
        if (scope.startsWith("receipt.upload:") || scope.startsWith("receipt.ocr.retry:")) {
            return "receipt";
        }
        return null;
    }

    /** 멱등성 범위와 결과 리소스 종류로 기존 리소스의 경로를 만든다. 알 수 없으면 null. */
    public static String resourceLocation(String scope, String resourceType, String resourceId) {
        if (resourceType == null || resourceId == null) {
            return null;
        }
        if ("trip".equals(resourceType)) {
            return "/api/v1/trips/" + resourceId;
        }
        String tripPlacePrefix = "trip.place.add:trip:";
        if ("trip_place".equals(resourceType) && scope.startsWith(tripPlacePrefix)) {
            return "/api/v1/trips/" + scope.substring(tripPlacePrefix.length()) + "/places/" + resourceId;
        }
        String tripId = tripIdOf(scope);
        if (tripId == null) {
            return null;
        }
        if ("expense".equals(resourceType)) {
            return "/api/v1/trips/" + tripId + "/expenses/" + resourceId;
        }
        if ("receipt".equals(resourceType)) {
            return "/api/v1/trips/" + tripId + "/receipts/" + resourceId;
        }
        return null;
    }

    /** `...:trip:{tripId}` 또는 `...:trip:{tripId}:receipt:{receiptId}` 범위에서 tripId를 꺼낸다. */
    private static String tripIdOf(String scope) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(":trip:([0-9]+)(?::|$)").matcher(scope);
        return matcher.find() ? matcher.group(1) : null;
    }

    private record StoredResponse(Map<String, String> headers, String contentType, JsonNode body) {
    }
}
