package com.ssafy.planner.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 공연 기능이 꺼져 있거나 키가 없을 때(결정 D46). 담아 둔 공연은 어느 경우에도 보인다. */
class PerformanceUnavailableIntegrationTest {
    abstract static class Support extends ApiIntegrationTestSupport {
        private final String code = "it" + UUID.randomUUID().toString().substring(0, 8);
        long performanceId;
        long tripId;

        @BeforeEach
        void savePerformance() {
            performanceId = insertPerformance(code + "a");
            tripId = insertTrip(userId, today().plusDays(1), today().plusDays(2));
            insertPlace(tripId, "담은 공연", 7000L);
            jdbcTemplate.update("UPDATE trip_places SET performance_id = ? WHERE trip_id = ?", performanceId, tripId);
        }

        @AfterEach
        void deletePerformances() {
            jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id = ?", tripId);
            jdbcTemplate.update("DELETE FROM performances WHERE external_id LIKE ?", code + "%");
        }

        long insertPerformance(String externalId) {
            Timestamp now = Timestamp.from(Instant.now());
            jdbcTemplate.update("INSERT INTO performances (external_id, name, start_date, end_date, price_text,"
                            + " price_state, sort_amount, detail_checked_at, last_seen_at, created_at, updated_at)"
                            + " VALUES (?, ?, ?, ?, '무료', 'FREE', 0, ?, ?, ?, ?)",
                    externalId, externalId, Date.valueOf(today()), Date.valueOf(today().plusDays(2)),
                    Timestamp.from(Instant.now().minusSeconds(3 * 86_400)), now, now, now);
            return jdbcTemplate.queryForObject(
                    "SELECT id FROM performances WHERE external_id = ?", Long.class, externalId);
        }

        long another() {
            return insertPerformance(code + "b");
        }

        ResultActions search() throws Exception {
            return mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer).param("keyword", code)
                    .param("from", today().toString()).param("to", today().plusDays(1).toString()));
        }

        ResultActions detail() throws Exception {
            return mockMvc.perform(get("/api/v1/performances/" + performanceId).header("Authorization", bearer));
        }

        ResultActions add(long id) throws Exception {
            return mockMvc.perform(post("/api/v1/trips/" + tripId + "/places").header("Authorization", bearer)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"performanceId\":\"" + id + "\"}"));
        }

        void expectSavedPlace() throws Exception {
            mockMvc.perform(get("/api/v1/trips/" + tripId + "/places").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].performanceId").value(Long.toString(performanceId)))
                    .andExpect(jsonPath("$[0].plannedCost").value(7000));
            add(performanceId).andExpect(status().isOk());
        }

        void expectSource(String expected) throws Exception {
            mockMvc.perform(get("/api/v1/price-sources").header("Authorization", bearer))
                    .andExpect(jsonPath("$.performance.status").value(expected));
        }
    }

    @Nested
    class TurnedOffByDefault extends Support {
        @Test
        void keepsOnlySavedPlaces() throws Exception {
            expectSource("UNAVAILABLE");
            for (ResultActions result : new ResultActions[] {search(), detail(), add(another())}) {
                result.andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.code").value("PRICE_SOURCE_UNAVAILABLE"));
            }
            expectSavedPlace();
        }
    }

    @Nested
    @TestPropertySource(properties = {"ssafy.performance.enabled=true", "ssafy.performance.service-key="})
    class EnabledWithoutAKey extends Support {
        @BeforeEach
        @AfterEach
        void forgetCollection() {
            jdbcTemplate.update("DELETE FROM performance_sync_state");
        }

        @Test
        void showsOnlyWhatWasCollected() throws Exception {
            expectSource("UNAVAILABLE");
            search().andExpect(status().isServiceUnavailable());
            detail().andExpect(status().isOk()).andExpect(jsonPath("$.fee.freshness").value("SAVED"));

            jdbcTemplate.update("INSERT INTO performance_sync_state VALUES (1, ?, ?)",
                    Timestamp.from(Instant.now()), Date.valueOf(today().plusDays(92)));
            expectSource("AVAILABLE");
            search().andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].priceState").value("FREE"))
                    .andExpect(jsonPath("$.collectedThrough").value(today().plusDays(92).toString()))
                    .andExpect(jsonPath("$.collectedAt").isNotEmpty());
            add(another()).andExpect(status().isCreated());
            expectSavedPlace();
        }
    }
}
