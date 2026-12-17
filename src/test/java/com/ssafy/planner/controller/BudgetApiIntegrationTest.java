package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class BudgetApiIntegrationTest extends ApiIntegrationTestSupport {

    @Test
    void budgetSummaryAggregatesPlacesCommonCostsAndActiveExpenses() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long placeA = insertPlace(tripId, "A", 10_000L);
        long placeB = insertPlace(tripId, "B", null);
        long removed = insertPlace(tripId, "removed", 99_000L);
        jdbcTemplate.update("UPDATE trip_places SET sort_order = -1 WHERE id = ?", placeB);
        jdbcTemplate.update("UPDATE trip_places SET removed_at = ? WHERE id = ?", Timestamp.from(Instant.now()), removed);
        jdbcTemplate.update(
                "INSERT INTO trip_common_budgets (trip_id, cost_type, planned_cost, initial_planned_cost, updated_at) "
                        + "VALUES (?, 'lodging', 20000, 15000, NOW())",
                tripId);
        insertExpense(tripId, placeA, "food", 3_000, today());
        insertExpense(tripId, null, "lodging", 5_000, today());
        insertExpense(tripId, null, "food", 1_000, today().minusDays(5));
        insertExpense(tripId, removed, "shopping", 2_000, today());
        long deleted = insertExpense(tripId, null, "transport", 70_000, today());
        jdbcTemplate.update("UPDATE expenses SET deleted_at = NOW(3) WHERE id = ?", deleted);

        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, quoted(tripVersion(tripId))))
                .andExpect(jsonPath("$.budget").value(50000))
                .andExpect(jsonPath("$.initialBudget").value(50000))
                .andExpect(jsonPath("$.spent").value(11000))
                .andExpect(jsonPath("$.remaining").value(39000))
                .andExpect(jsonPath("$.spentRate").value(0.22))
                .andExpect(jsonPath("$.allocated").value(30000))
                .andExpect(jsonPath("$.unallocated").value(20000))
                .andExpect(jsonPath("$.initialAllocated").value(15000))
                .andExpect(jsonPath("$.initialPlanFrozenAt").isNotEmpty())
                .andExpect(jsonPath("$.places", hasSize(2)))
                .andExpect(jsonPath("$.places[0].tripPlaceId").value(Long.toString(placeB)))
                .andExpect(jsonPath("$.places[0].plannedCost").isEmpty())
                .andExpect(jsonPath("$.places[0].spent").value(0))
                .andExpect(jsonPath("$.places[1].name").value("A"))
                .andExpect(jsonPath("$.places[1].plannedCost").value(10000))
                .andExpect(jsonPath("$.places[1].includedInInitialPlan").value(false))
                .andExpect(jsonPath("$.places[1].spent").value(3000))
                .andExpect(jsonPath("$.commonCosts", hasSize(3)))
                .andExpect(jsonPath("$.commonCosts[0].costType").value("transport"))
                .andExpect(jsonPath("$.commonCosts[0].plannedCost").isEmpty())
                .andExpect(jsonPath("$.commonCosts[0].spent").value(0))
                .andExpect(jsonPath("$.commonCosts[1].costType").value("lodging"))
                .andExpect(jsonPath("$.commonCosts[1].plannedCost").value(20000))
                .andExpect(jsonPath("$.commonCosts[1].initialPlannedCost").value(15000))
                .andExpect(jsonPath("$.commonCosts[1].spent").value(5000))
                .andExpect(jsonPath("$.commonCosts[2].costType").value("etc"))
                .andExpect(jsonPath("$.commonCosts[2].spent").value(1000))
                .andExpect(jsonPath("$.version").value(tripVersion(tripId)));

        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void nullBudgetYieldsNullDerivedValues() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(3), today().plusDays(4), null);

        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.budget").isEmpty())
                .andExpect(jsonPath("$.remaining").isEmpty())
                .andExpect(jsonPath("$.spentRate").isEmpty())
                .andExpect(jsonPath("$.unallocated").isEmpty())
                .andExpect(jsonPath("$.initialAllocated").isEmpty())
                .andExpect(jsonPath("$.initialPlanFrozenAt").isEmpty());
    }

    @Test
    void replaceBudgetEnforcesPreconditionsAndFixesInitialBudgetOnce() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(3), today().plusDays(4), null);
        String body = "{\"budget\":70000,\"commonCosts\":{\"transport\":10000,\"lodging\":null,\"etc\":0}}";

        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, null, body))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"7\"", body))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "0", body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", otherBearer, "\"0\"", body))
                .andExpect(status().isNotFound());
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"0\"",
                        "{\"budget\":-1,\"commonCosts\":{\"transport\":null,\"lodging\":null,\"etc\":null}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_BUDGET"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"0\"",
                        "{\"budget\":1000,\"commonCosts\":{\"transport\":null,\"lodging\":-5}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("commonCosts.lodging"))
                .andExpect(jsonPath("$.errors[1].field").value("commonCosts.etc"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"0\"", "{\"budget\":1000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("commonCosts"));

        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"0\"", body))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
                .andExpect(jsonPath("$.budget").value(70000))
                .andExpect(jsonPath("$.initialBudget").value(70000))
                .andExpect(jsonPath("$.allocated").value(10000))
                .andExpect(jsonPath("$.unallocated").value(60000))
                .andExpect(jsonPath("$.commonCosts[0].plannedCost").value(10000))
                .andExpect(jsonPath("$.commonCosts[1].plannedCost").isEmpty())
                .andExpect(jsonPath("$.commonCosts[2].plannedCost").value(0))
                .andExpect(jsonPath("$.version").value(1));

        // 같은 본문 반복은 변경이 없어 버전이 그대로다.
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"1\"", body))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""));

        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, "\"1\"",
                        "{\"budget\":80000,\"commonCosts\":{\"transport\":10000,\"lodging\":null,\"etc\":0}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.budget").value(80000))
                .andExpect(jsonPath("$.initialBudget").value(70000))
                .andExpect(jsonPath("$.version").value(2));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT budget_version FROM trips WHERE id = ?", Long.class, tripId));

        mockMvc.perform(get("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.budget").value(80000))
                .andExpect(jsonPath("$.initialBudget").value(70000));
    }

    @Test
    void completedAndDeletedTripsRejectBudgetWrites() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(2), today());
        long version = tripVersion(tripId);
        jdbcTemplate.update("UPDATE trips SET completed_at = NOW() WHERE id = ?", tripId);
        long placeId = insertPlace(tripId, "P", null);
        String body = "{\"budget\":1,\"commonCosts\":{\"transport\":null,\"lodging\":null,\"etc\":null}}";

        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, quoted(version), body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/places/" + placeId + "/budget", bearer,
                        quoted(version), "{\"plannedCost\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));

        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", tripId);
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/budget", bearer, quoted(version), body))
                .andExpect(status().isNotFound());
    }

    @Test
    void replacePlaceBudgetUsesTripVersionAndValidatesAmount() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(2));
        long placeId = insertPlace(tripId, "P", null);
        long removedId = insertPlace(tripId, "R", null);
        jdbcTemplate.update("UPDATE trip_places SET removed_at = NOW() WHERE id = ?", removedId);
        long otherTrip = insertTrip(otherUserId, today().plusDays(1), today().plusDays(2));
        long otherPlace = insertPlace(otherTrip, "O", null);
        String path = "/api/v1/trips/" + tripId + "/places/" + placeId + "/budget";

        mockMvc.perform(putJson(path, bearer, null, "{\"plannedCost\":1}"))
                .andExpect(status().isPreconditionRequired());
        mockMvc.perform(putJson(path, bearer, "\"5\"", "{\"plannedCost\":1}"))
                .andExpect(status().isPreconditionFailed());
        mockMvc.perform(putJson(path, bearer, "\"0\"", "{\"plannedCost\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("plannedCost"));
        mockMvc.perform(putJson(path, bearer, "\"0\"", "{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/places/" + removedId + "/budget", bearer, "\"0\"",
                        "{\"plannedCost\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(putJson("/api/v1/trips/" + tripId + "/places/" + otherPlace + "/budget", bearer, "\"0\"",
                        "{\"plannedCost\":1}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(putJson(path, bearer, "\"0\"", "{\"plannedCost\":12000}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
                .andExpect(jsonPath("$.id").value(Long.toString(placeId)))
                .andExpect(jsonPath("$.plannedCost").value(12000));
        mockMvc.perform(putJson(path, bearer, "\"1\"", "{\"plannedCost\":null}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
                .andExpect(jsonPath("$.plannedCost").isEmpty());
    }

    private static MockHttpServletRequestBuilder putJson(String path, String auth, String ifMatch, String body) {
        MockHttpServletRequestBuilder builder = put(path)
                .header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return ifMatch == null ? builder : builder.header(HttpHeaders.IF_MATCH, ifMatch);
    }
}
