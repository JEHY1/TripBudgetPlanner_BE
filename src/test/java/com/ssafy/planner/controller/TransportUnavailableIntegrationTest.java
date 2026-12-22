package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 기능을 껐을 때(기본값)와 키 없이 켰을 때. 두 경우 모두 서버는 뜬다. */
class TransportUnavailableIntegrationTest {
    abstract static class Support extends ApiIntegrationTestSupport {
        private final String code = "it" + UUID.randomUUID().toString().substring(0, 8);
        protected long from;
        protected long to;

        @BeforeEach
        void insertNodes() {
            from = node("A");
            to = node("B");
            jdbcTemplate.update(
                    """
                    INSERT INTO transport_fare_cache
                        (origin_node_id, destination_node_id, service_date, state, trips, fetched_at)
                    VALUES (?, ?, ?, 'FARES', ?, ?)
                    """,
                    from, to, Date.valueOf(today().plusDays(1)),
                    "[{\"grade\":\"KTX\",\"fare\":54400,\"departAt\":\"" + today().plusDays(1) + "T09:00:00\"}]",
                    Timestamp.from(Instant.now().minusSeconds(3 * 86_400)));
        }

        @AfterEach
        void deleteNodes() {
            jdbcTemplate.update("DELETE FROM transport_fare_cache WHERE origin_node_id = ?", from);
            jdbcTemplate.update("DELETE FROM transport_nodes WHERE id IN (?, ?)", from, to);
        }

        private long node(String name) {
            jdbcTemplate.update(
                    "INSERT INTO transport_nodes (mode, external_id, name, synced_at) VALUES ('TRAIN', ?, ?, ?)",
                    code + name, code + name, Timestamp.from(Instant.now()));
            return jdbcTemplate.queryForObject(
                    "SELECT id FROM transport_nodes WHERE external_id = ?", Long.class, code + name);
        }

        ResultActions fares(int days) throws Exception {
            return mockMvc.perform(get("/api/v1/transport-fares").header("Authorization", bearer)
                    .param("originId", Long.toString(from)).param("destinationId", Long.toString(to))
                    .param("date", today().plusDays(days).toString()));
        }

        ResultActions nodes() throws Exception {
            return mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                    .param("mode", "TRAIN").param("keyword", code));
        }

        void expectUnavailableSources() throws Exception {
            mockMvc.perform(get("/api/v1/price-sources").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.transport", hasSize(4)))
                    .andExpect(jsonPath("$.transport[2].status").value("UNAVAILABLE"))
                    .andExpect(jsonPath("$.transport[2].searchableDays").isEmpty())
                    .andExpect(jsonPath("$.transport[2].bookingLinks", hasSize(1)))
                    .andExpect(jsonPath("$.transport[3].status").value("LINK_ONLY"));
        }
    }

    @Nested
    class TurnedOffByDefault extends Support {
        @Test
        void hidesEvenSavedFares() throws Exception {
            expectUnavailableSources();
            fares(1).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("PRICE_SOURCE_UNAVAILABLE"));
            nodes().andExpect(status().isServiceUnavailable());
        }
    }

    @Nested
    @TestPropertySource(properties = {"ssafy.transport.enabled=true", "ssafy.transport.service-key="})
    class EnabledWithoutAKey extends Support {
        @Test
        void showsOnlySavedFares() throws Exception {
            expectUnavailableSources();
            fares(1).andExpect(status().isOk()).andExpect(jsonPath("$.freshness").value("SAVED"));
            fares(2).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("PRICE_SOURCE_UNAVAILABLE"));
            nodes().andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        }
    }
}
