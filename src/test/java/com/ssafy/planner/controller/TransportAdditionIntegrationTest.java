package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 교통비를 예산에 더하기(결정 D44, D45). 운임 조회가 꺼져 있어도 된다. */
class TransportAdditionIntegrationTest extends ApiIntegrationTestSupport {
    private static final String BUS = item("EXPRESS_BUS", "STANDARD_FARE", "86600");

    private long tripId;
    private long version;

    @BeforeEach
    void createTrip() {
        tripId = insertTrip(userId, today().plusDays(10), today().plusDays(12), 300_000L);
        version = tripVersion(tripId);
    }

    @Test
    void addsMixedLegsAndKeepsManualAmountsApart() throws Exception {
        add(key(), quoted(version), BUS, item("FLIGHT", "MANUAL", "70000"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", quoted(version + 1)))
                .andExpect(jsonPath("$.addedAmount").value(156_600))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].source").value("STANDARD_FARE"))
                .andExpect(jsonPath("$.items[1].mode").value("FLIGHT"))
                .andExpect(jsonPath("$.items[1].source").value("MANUAL"))
                .andExpect(jsonPath("$.items[1].amount").value(70_000))
                .andExpect(jsonPath("$.budget.commonCosts[?(@.costType == 'transport')].plannedCost").value(156_600))
                .andExpect(jsonPath("$.budget.unallocated").value(143_400))
                .andExpect(jsonPath("$.budget.version").value(version + 1));

        add(key(), quoted(version + 1), item("FLIGHT", "MANUAL", "1")).andExpect(status().isOk());
        assertEquals(156_601L, transport());
    }

    @Test
    void replaysTheSameKeyWithoutAddingTwice() throws Exception {
        String key = key();
        String first = add(key, quoted(version), BUS).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        // 응답을 못 받고 다시 읽은 뒤 새 버전으로 보내도 첫 결과다
        String replay = add(key, quoted(tripVersion(tripId)), BUS).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();
        assertEquals(first, replay);
        add(key, quoted(tripVersion(tripId)), item("EXPRESS_BUS", "MANUAL", "86600"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        // 다른 키로 두 번 누르면 버전이 다르다
        add(key(), quoted(version), BUS).andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertEquals(86_600L, transport());
    }

    @Test
    void addsOnceForConcurrentRequests() throws Exception {
        String key = key();
        List<MockHttpServletResponse> sameKey = concurrently(() -> request(key, quoted(version), bearer, BUS));
        assertEquals(List.of(200, 200, 200, 200), sameKey.stream().map(MockHttpServletResponse::getStatus).toList());
        assertEquals(3, sameKey.stream().filter(response -> response.getHeader("Idempotency-Replayed") != null).count());
        assertEquals(86_600L, transport());

        long next = tripVersion(tripId);
        List<Integer> otherKeys = concurrently(() -> request(key(), quoted(next), bearer, BUS)).stream()
                .map(MockHttpServletResponse::getStatus).sorted().toList();
        assertEquals(List.of(200, 412, 412, 412), otherKeys);
        assertEquals(173_200L, transport());
    }

    @Test
    void hidesOtherUsersTripsAndRejectsCompletedOnes() throws Exception {
        mockMvc.perform(request(key(), quoted(version), otherBearer, BUS)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/budget/transport-additions"))
                .andExpect(status().isUnauthorized());
        jdbcTemplate.update("UPDATE trips SET completed_at = ? WHERE id = ?", Timestamp.from(Instant.now()), tripId);
        add(key(), quoted(version), BUS).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_common_budgets WHERE trip_id = ?", Integer.class, tripId));
    }

    @Test
    void rejectsInvalidInputWithoutUsingTheKey() throws Exception {
        String key = key();
        add(key, quoted(version), item("FLIGHT", "STANDARD_FARE", "70000")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("items[0].source"))
                .andExpect(jsonPath("$.errors[0].code").value("NOT_ALLOWED"));
        for (String amount : List.of("0", "-1", "1.5", "\"100\"", "null", "9007199254740992")) {
            add(key, quoted(version), item("TRAIN", "MANUAL", amount)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("items[0].amount"));
        }
        add(key, quoted(version), "{\"mode\":\"TRAIN\",\"amount\":1}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("items[0].source"));
        add(key, quoted(version), item("SHIP", "MANUAL", "1")).andExpect(status().isBadRequest());
        add(key, quoted(version)).andExpect(status().isBadRequest());
        add(key, quoted(version), "null").andExpect(status().isBadRequest());
        add(key, quoted(version), BUS, BUS, BUS, BUS, BUS).andExpect(status().isBadRequest());
        add(key, null, BUS).andExpect(status().isPreconditionRequired());
        add(key, "1", BUS).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        add(null, quoted(version), BUS).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        add(key, quoted(version), BUS).andExpect(status().isOk());

        add(key(), quoted(version + 1), item("TRAIN", "MANUAL", "9007199254740991")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("items"));
        assertEquals(86_600L, transport());
    }

    private ResultActions add(String key, String ifMatch, String... items) throws Exception {
        return mockMvc.perform(request(key, ifMatch, bearer, items));
    }

    private MockHttpServletRequestBuilder request(
            String key, String ifMatch, String authorization, String... items) {
        MockHttpServletRequestBuilder request = post("/api/v1/trips/" + tripId + "/budget/transport-additions")
                .header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[" + String.join(",", items) + "]}");
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return request;
    }

    private List<MockHttpServletResponse> concurrently(
            java.util.function.Supplier<MockHttpServletRequestBuilder> request) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(4);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    return mockMvc.perform(request.get()).andReturn().getResponse();
                }));
            }
            List<MockHttpServletResponse> responses = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get());
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }

    private long transport() {
        return jdbcTemplate.queryForObject(
                "SELECT planned_cost FROM trip_common_budgets WHERE trip_id = ? AND cost_type = 'transport'",
                Long.class, tripId);
    }

    private static String item(String mode, String source, String amount) {
        return "{\"mode\":\"" + mode + "\",\"source\":\"" + source + "\",\"amount\":" + amount + "}";
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
