package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 입장료 안내가 꺼져 있거나 키가 없을 때(결정 D47). */
class PlaceFeeUnavailableIntegrationTest {
    abstract static class Support extends ApiIntegrationTestSupport {
        private final String code = "it" + UUID.randomUUID().toString().substring(0, 8);
        long stored;
        long unchecked;
        long tripId;

        @BeforeEach
        void savePlaces() {
            tripId = insertTrip(userId, today().plusDays(1), today().plusDays(2));
            stored = save("a");
            unchecked = save("b");
            jdbcTemplate.update("INSERT INTO attraction_fees VALUES (?, '무료', '2026-01-01')", stored);
        }

        @AfterEach
        void deletePlaces() {
            jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id = ?", tripId);
            jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", code + "%");
        }

        private long save(String suffix) {
            jdbcTemplate.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name,"
                    + " synced_at, created_at, updated_at)"
                    + " VALUES (?, '14', (SELECT id FROM regions WHERE code = '1'), ?, NOW(), NOW(), NOW())",
                    code + suffix, suffix);
            long id = jdbcTemplate.queryForObject(
                    "SELECT id FROM attractions WHERE external_content_id = ?", Long.class, code + suffix);
            jdbcTemplate.update(
                    "UPDATE trip_places SET attraction_id = ? WHERE id = ?", id, insertPlace(tripId, suffix, null));
            return id;
        }

        ResultActions fees() throws Exception {
            return mockMvc.perform(get("/api/v1/trips/" + tripId + "/place-fees").header("Authorization", bearer)
                    .param("from", today().toString()).param("to", today().plusDays(1).toString()));
        }

        ResultActions fee(long id) throws Exception {
            return mockMvc.perform(get("/api/v1/attractions/" + id + "/fee").header("Authorization", bearer));
        }

        void expectSource(String expected) throws Exception {
            mockMvc.perform(get("/api/v1/price-sources").header("Authorization", bearer))
                    .andExpect(jsonPath("$.placeFee.status").value(expected));
        }
    }

    @Nested
    class TurnedOffByDefault extends Support {
        @Test
        void answersUnavailable() throws Exception {
            expectSource("UNAVAILABLE");
            for (ResultActions result : new ResultActions[] {fees(), fee(stored)}) {
                result.andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.code").value("PRICE_SOURCE_UNAVAILABLE"));
            }
        }
    }

    @Nested
    @TestPropertySource(properties = {"ssafy.tourapi.fee-enabled=true", "ssafy.tourapi.service-key="})
    class EnabledWithoutAKey extends Support {
        @Test
        void showsStoredTextOnly() throws Exception {
            expectSource("AVAILABLE");
            fees().andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(2)))
                    .andExpect(jsonPath("$.items[0].fee.priceState").value("FREE"))
                    .andExpect(jsonPath("$.items[0].fee.freshness").value("SAVED"))
                    .andExpect(jsonPath("$.items[0].feeState").value("SKIPPED"))
                    .andExpect(jsonPath("$.items[1].fee.priceState").value("UNCHECKED"))
                    .andExpect(jsonPath("$.items[1].feeState").value("SKIPPED"));
            fee(unchecked).andExpect(status().isOk()).andExpect(jsonPath("$.feeState").value("SKIPPED"));
        }
    }
}
