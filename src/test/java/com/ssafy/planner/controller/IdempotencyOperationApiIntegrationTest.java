package com.ssafy.planner.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.security.SecretDigests;
import com.ssafy.planner.service.TripIdempotencyCrypto;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class IdempotencyOperationApiIntegrationTest extends ApiIntegrationTestSupport {
    private static final String PATH = "/api/v1/idempotency-operations/";

    /** application.properties 기본값과 같다(ssafy.idempotency.lookup-max-requests, lookup-window). */
    private static final int LOOKUP_LIMIT = 60;
    private static final String RATE_LIMIT_SCOPE = "idempotency-lookup:user";

    @Autowired
    private TripIdempotencyCrypto crypto;

    @Autowired
    private SecretDigests digests;

    @AfterEach
    void removeRateLimitBuckets() {
        for (long id : new long[] {userId, otherUserId}) {
            jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?", bucketKey(id));
        }
    }

    @Test
    void lookupsWithinLimitPassAndExcessReturns429WithRetryAfter() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String scope = "expense.create:trip:" + tripId;
        for (int i = 0; i < LOOKUP_LIMIT; i++) {
            // 404와 키 형식 400도 한도에 포함된다.
            lookup(bearer, i % 2 == 0 ? newKey() : "bad-key", scope)
                    .andExpect(status().is4xxClientError())
                    .andExpect(jsonPath("$.code").value(i % 2 == 0
                            ? "IDEMPOTENCY_OPERATION_NOT_FOUND"
                            : "IDEMPOTENCY_KEY_INVALID"));
        }
        String retryAfter = lookup(bearer, newKey(), scope)
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andReturn().getResponse().getHeader(HttpHeaders.RETRY_AFTER);
        long seconds = Long.parseLong(retryAfter);
        assertTrue(seconds >= 1 && seconds <= 60, "Retry-After=" + retryAfter);
        // 거부된 요청은 횟수에 더하지 않고, 계속 429다.
        lookup(bearer, newKey(), scope).andExpect(status().isTooManyRequests());
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT attempts FROM auth_login_rate_limits WHERE scope_hash = ?", Integer.class, bucketKey(userId))
                == LOOKUP_LIMIT);
    }

    @Test
    void rateLimitIsPerUserAndRecoversAfterWindow() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long otherTrip = insertTrip(otherUserId, today(), today());
        String scope = "expense.create:trip:" + tripId;
        for (int i = 0; i < LOOKUP_LIMIT; i++) {
            lookup(bearer, newKey(), scope).andExpect(status().isNotFound());
        }
        lookup(bearer, newKey(), scope).andExpect(status().isTooManyRequests());

        // 다른 사용자는 영향을 받지 않는다.
        lookup(otherBearer, newKey(), "expense.create:trip:" + otherTrip)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));

        // 창(1분)이 지나면 회복한다.
        jdbcTemplate.update(
                """
                UPDATE auth_login_rate_limits
                SET window_started_at = window_started_at - INTERVAL 61 SECOND
                WHERE scope_hash = ?
                """,
                bucketKey(userId));
        lookup(bearer, newKey(), scope)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT attempts FROM auth_login_rate_limits WHERE scope_hash = ?", Integer.class, bucketKey(userId))
                == 1);
    }

    private byte[] bucketKey(long ownerId) {
        return digests.rateLimitScopeHash(RATE_LIMIT_SCOPE, Long.toString(ownerId));
    }

    @Test
    void completedOperationReturnsResourceReference() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String key = newKey();
        String scope = "expense.create:trip:" + tripId;
        String location = mockMvc.perform(post("/api/v1/trips/" + tripId + "/expenses")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1000,\"spentOn\":\""
                                + today() + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        String expenseId = location.substring(location.lastIndexOf('/') + 1);

        lookup(bearer, key, scope)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.resourceType").value("expense"))
                .andExpect(jsonPath("$.resourceId").value(expenseId))
                .andExpect(jsonPath("$.resourceLocation").value("/api/v1/trips/" + tripId + "/expenses/" + expenseId))
                .andExpect(jsonPath("$.completedAt").isString())
                .andExpect(jsonPath("$.replayAvailableUntil").isString());

        // 같은 키라도 다른 scope는 독립 기록이다.
        lookup(bearer, key, "trip.place.add:trip:" + tripId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));
    }

    @Test
    void failedOperationReportsFailedWithoutResource() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String key = newKey();
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/expenses")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\""
                                + today().plusDays(1) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXPENSE_DATE_IN_FUTURE"));

        lookup(bearer, key, "expense.create:trip:" + tripId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FAILED"))
                .andExpect(jsonPath("$.resourceType").isEmpty())
                .andExpect(jsonPath("$.resourceId").isEmpty())
                .andExpect(jsonPath("$.resourceLocation").isEmpty())
                .andExpect(jsonPath("$.completedAt").isString())
                .andExpect(jsonPath("$.replayAvailableUntil").isString());
    }

    @Test
    void inProgressOperationReturns202WithRetryAfter() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        String key = newKey();
        String scope = "trip.place.add:trip:" + tripId;
        insertOperation(userId, scope, key, "IN_PROGRESS", null, null, null, null);

        lookup(bearer, key, scope)
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(jsonPath("$.state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.resourceType").isEmpty())
                .andExpect(jsonPath("$.resourceId").isEmpty())
                .andExpect(jsonPath("$.resourceLocation").isEmpty())
                .andExpect(jsonPath("$.completedAt").isEmpty())
                .andExpect(jsonPath("$.replayAvailableUntil").isEmpty());
    }

    @Test
    void expiredReplayReturnsResultExpiredWithResourceReference() throws Exception {
        String key = newKey();
        String scope = "trip.create:user:" + userId;
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        Instant completedAt = Instant.now().minus(91, ChronoUnit.DAYS);
        // 정리 배치가 아직 돌지 않아 envelope가 남아 있어도 만료 시각이 지났으면 RESULT_EXPIRED.
        insertOperation(userId, scope, key, "SUCCEEDED", "trip", Long.toString(tripId),
                completedAt, completedAt.plus(90, ChronoUnit.DAYS));

        lookup(bearer, key, scope)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("RESULT_EXPIRED"))
                .andExpect(jsonPath("$.resourceType").value("trip"))
                .andExpect(jsonPath("$.resourceId").value(Long.toString(tripId)))
                .andExpect(jsonPath("$.resourceLocation").value("/api/v1/trips/" + tripId))
                .andExpect(jsonPath("$.completedAt").isString())
                .andExpect(jsonPath("$.replayAvailableUntil").isEmpty());
    }

    @Test
    void unknownKeyReturns404() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        lookup(bearer, newKey(), "expense.create:trip:" + tripId)
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"))
                .andExpect(jsonPath("$.traceId").isString());
    }

    @Test
    void otherUsersKeyIsIndistinguishableFromMissing() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        String key = newKey();
        String tripScope = "expense.create:trip:" + tripId;
        String userScope = "trip.create:user:" + userId;
        insertOperation(userId, tripScope, key, "SUCCEEDED", "expense", "1",
                Instant.now(), Instant.now().plus(90, ChronoUnit.DAYS));
        insertOperation(userId, userScope, key, "SUCCEEDED", "trip", Long.toString(tripId),
                Instant.now(), Instant.now().plus(90, ChronoUnit.DAYS));

        // 다른 사용자가 같은 키·scope로 조회해도 존재를 알 수 없다.
        lookup(otherBearer, key, tripScope)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));
        lookup(otherBearer, key, userScope)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));
        // 자기 여행 scope로 남은 기록이 있어도 다른 사용자의 여행 scope는 404.
        long otherTrip = insertTrip(otherUserId, today(), today());
        String foreignScope = "expense.create:trip:" + otherTrip;
        insertOperation(userId, foreignScope, key, "FAILED", null, null,
                Instant.now(), Instant.now().plus(90, ChronoUnit.DAYS));
        lookup(bearer, key, foreignScope)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_OPERATION_NOT_FOUND"));

        lookup(bearer, key, tripScope).andExpect(status().isOk());
    }

    @Test
    void malformedKeyOrScopeReturns400() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String scope = "expense.create:trip:" + tripId;
        for (String badKey : new String[] {
                "not-a-uuid",
                UUID.randomUUID().toString().toUpperCase(),
                "123e4567-e89b-12d3-a456-426614174000"}) {
            lookup(bearer, badKey, scope)
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));
        }
        for (String badScope : new String[] {"", "expense.create:trip:abc", "trip.delete:trip:" + tripId}) {
            lookup(bearer, newKey(), badScope)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.errors[0].field").value("operationScope"));
        }
        mockMvc.perform(get(PATH + newKey()).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void lookupRequiresAuthentication() throws Exception {
        mockMvc.perform(get(PATH + newKey()).param("operationScope", "trip.create:user:" + userId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private ResultActions lookup(String authorization, String key, String scope) throws Exception {
        return mockMvc.perform(get(PATH + key)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .param("operationScope", scope));
    }

    private void insertOperation(
            long ownerId,
            String scope,
            String key,
            String state,
            String resourceType,
            String resourceId,
            Instant completedAt,
            Instant responseExpiresAt) {
        jdbcTemplate.update(
                """
                INSERT INTO idempotency_operations
                    (user_id, operation_scope, key_digest, request_fingerprint, state, response_status,
                     response_envelope_encrypted, resource_type, resource_id, created_at, completed_at,
                     response_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ownerId,
                scope,
                crypto.digest("key:" + key),
                crypto.digest("fingerprint:" + UUID.randomUUID()),
                state,
                completedAt == null ? null : 201,
                completedAt == null ? null : crypto.encrypt("{}".getBytes()),
                resourceType,
                resourceId,
                Timestamp.from(Instant.now()),
                completedAt == null ? null : Timestamp.from(completedAt),
                responseExpiresAt == null ? null : Timestamp.from(responseExpiresAt));
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
