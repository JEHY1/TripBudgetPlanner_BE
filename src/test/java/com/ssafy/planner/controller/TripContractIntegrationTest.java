package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.security.JwtService;
import com.ssafy.planner.security.SecretDigests;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 로컬 DB(local 개발 DB)에 대해 계약 동작을 확인한다. 테스트가 만든 사용자·여행은 끝나면 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TripContractIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private AuthRepository authRepository;

    @Autowired
    private SecretDigests secretDigests;

    private long userId;
    private long otherUserId;
    private String bearer;
    private String otherBearer;

    @BeforeEach
    void createUsers() {
        userId = insertUser();
        otherUserId = insertUser();
        bearer = bearerFor(userId);
        otherBearer = bearerFor(otherUserId);
    }

    /** 로그인처럼 세션 행을 만들고 그 세션의 액세스 토큰을 발급한다. */
    private String bearerFor(long id) {
        UUID sessionId = UUID.randomUUID();
        Instant now = Instant.now();
        authRepository.createRefreshSession(
                id, secretDigests.refreshTokenHash(sessionId.toString()), sessionId, now, now.plusSeconds(3600));
        return "Bearer " + jwtService.issue(new UserAccount(id, "it", "x", "it", false), sessionId).value();
    }

    @AfterEach
    void cleanUp() {
        for (long id : new long[] {userId, otherUserId}) {
            jdbcTemplate.update("DELETE FROM idempotency_operations WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (SELECT id FROM trips WHERE user_id = ?)", id);
            jdbcTemplate.update("DELETE FROM trips WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM refresh_sessions WHERE user_id = ? ORDER BY id", id);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", id);
        }
    }

    @Test
    void attractionSearchAndDetailRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/attractions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/attractions/1"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/attractions").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20));
        mockMvc.perform(get("/api/v1/attractions").param("size", "101").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mockMvc.perform(get("/api/v1/attraction-types"))
                .andExpect(status().isOk());
    }

    @Test
    void deleteTripFollowsIfMatchOwnershipAndSoftDeleteRules() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(5), today().plusDays(6));

        mockMvc.perform(get("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.initialBudget").value(50000));

        mockMvc.perform(delete("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        mockMvc.perform(delete("/api/v1/trips/" + tripId)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"9\""))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mockMvc.perform(delete("/api/v1/trips/" + tripId)
                        .header(HttpHeaders.AUTHORIZATION, otherBearer)
                        .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        mockMvc.perform(delete("/api/v1/trips/" + tripId)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/places").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(Long.toString(tripId)))));
        mockMvc.perform(delete("/api/v1/trips/" + tripId)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"1\""))
                .andExpect(status().isNotFound());

        Timestamp deletedAt = jdbcTemplate.queryForObject(
                "SELECT deleted_at FROM trips WHERE id = ?", Timestamp.class, tripId);
        org.junit.jupiter.api.Assertions.assertNotNull(deletedAt, "row is retained with deleted_at set");
    }

    @Test
    void removeTripPlaceRequiresIfMatch() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        long placeId = insertPlace(tripId, "Remove me");
        long completedPlaceId = insertPlace(tripId, "Keep me");
        String path = "/api/v1/trips/" + tripId + "/places/" + placeId;
        long version = currentVersion(tripId);

        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"" + (version + 5) + "\""))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, otherBearer)
                        .header(HttpHeaders.IF_MATCH, "\"" + version + "\""))
                .andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertNull(jdbcTemplate.queryForObject(
                "SELECT removed_at FROM trip_places WHERE id = ?", Timestamp.class, placeId));

        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"" + version + "\""))
                .andExpect(status().isNoContent())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.ETAG, "\"" + (version + 1) + "\""));
        // 이미 제거된 장소의 재시도는 204를 유지하지만 If-Match 헤더는 여전히 필요하다.
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"" + version + "\""))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isPreconditionRequired());

        jdbcTemplate.update("UPDATE trips SET completed_at = NOW(3) WHERE id = ?", tripId);
        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/places/" + completedPlaceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"" + currentVersion(tripId) + "\""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
    }

    @Test
    void startedTripDatesCanBeChangedAndTripStatusIsRecomputed() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(2));

        mockMvc.perform(patch("/api/v1/trips/" + tripId)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"" + today().plusDays(3) + "\",\"endDate\":\""
                                + today().plusDays(4) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PLANNING"))
                .andExpect(jsonPath("$.initialBudget").value(50000));
    }

    @Test
    void createTripReturnsInitialBudgetAndReplaysIdempotently() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = "{\"name\":\"it trip\",\"regionId\":null,\"startDate\":\"" + today().plusDays(10)
                + "\",\"endDate\":\"" + today().plusDays(11) + "\",\"budget\":120000}";

        mockMvc.perform(post("/api/v1/trips")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.startDate").value(today().plusDays(10).toString()))
                .andExpect(jsonPath("$.budget").value(120000))
                .andExpect(jsonPath("$.initialBudget").value(120000))
                .andExpect(jsonPath("$.status").value("PLANNING"));

        mockMvc.perform(post("/api/v1/trips")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.startDate").value(today().plusDays(10).toString()))
                .andExpect(jsonPath("$.initialBudget").value(120000));
    }

    @Test
    void beanValidationErrorsIncludeFieldDetails() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"\",\"password\":\"12345678\",\"nickname\":\"n\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("loginId"))
                .andExpect(jsonPath("$.errors[0].code").value("NOT_BLANK"))
                .andExpect(jsonPath("$.expenseId").doesNotExist())
                .andExpect(jsonPath("$.traceId", not(nullValue())));
    }

    private long insertUser() {
        String loginId = "it-" + UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                "INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                loginId, "not-a-real-hash", "it", now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM users WHERE login_id = ?", Long.class, loginId);
    }

    private long insertTrip(long ownerId, LocalDate startDate, LocalDate endDate) {
        Timestamp now = Timestamp.from(Instant.now());
        String name = "it-" + UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO trips (user_id, name, start_date, end_date, budget, initial_budget,
                                   initial_plan_frozen_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, 50000, 50000, ?, ?, ?)
                """,
                ownerId, name, Date.valueOf(startDate), Date.valueOf(endDate),
                startDate.isAfter(today()) ? null : now, now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM trips WHERE name = ?", Long.class, name);
    }

    private long insertPlace(long tripId, String name) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO trip_places (trip_id, attraction_id, name, created_at, updated_at)
                VALUES (?, NULL, ?, ?, ?)
                """,
                tripId, name, now, now);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM trip_places WHERE trip_id = ? AND name = ?", Long.class, tripId, name);
    }

    private long currentVersion(long tripId) {
        return jdbcTemplate.queryForObject("SELECT data_version FROM trips WHERE id = ?", Long.class, tripId);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Seoul"));
    }
}
