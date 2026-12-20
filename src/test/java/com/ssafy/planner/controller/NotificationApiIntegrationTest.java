package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.service.DailyReportService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class NotificationApiIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private DailyReportService dailyReportService;

    @Test
    void dailyReportCreatesDedupedNotificationsPerBudgetVersion() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertExpense(tripId, null, "food", 45_000, today());

        dailyReportService.generateFor(tripId, today());
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), types(tripId));
        String reportId = jdbcTemplate.queryForObject(
                "SELECT CAST(id AS CHAR) FROM reports WHERE trip_id = ? AND report_date = ?",
                String.class, tripId, java.sql.Date.valueOf(today()));

        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.unreadCount").value(3))
                .andExpect(jsonPath("$.nextCursor").isEmpty())
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].dedupeKey")
                        .value("trip:" + tripId + ":budget:v0:threshold:80"))
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].payload.spentAmount").value(45000))
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].payload.budgetAmount").value(50000))
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].payload.thresholdPercent").value(80))
                .andExpect(jsonPath("$.items[?(@.type == 'DAILY_REPORT')].dedupeKey")
                        .value("trip:" + tripId + ":daily-report:" + today()))
                .andExpect(jsonPath("$.items[?(@.type == 'DAILY_REPORT')].reportId").value(reportId))
                .andExpect(jsonPath("$.items[?(@.type == 'DAILY_TARGET_EXCEEDED')].payload.recommendedAmount")
                        .value(25000))
                .andExpect(jsonPath("$.items[0].tripId").value(Long.toString(tripId)))
                .andExpect(jsonPath("$.items[0].payloadVersion").value(1))
                .andExpect(jsonPath("$.items[0].readAt").isEmpty());

        // 다른 날짜: 같은 예산 버전의 80% 알림은 다시 만들지 않는다.
        dailyReportService.generateFor(tripId, today().minusDays(1));
        assertEquals(4, types(tripId).size());

        // 예산 값 변경(budget_version 증가) 뒤에는 새 임계 사이클.
        mockMvc.perform(put("/api/v1/trips/" + tripId + "/budget")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"budget\":40000,\"commonCosts\":{\"transport\":null,\"lodging\":null,\"etc\":null}}"))
                .andExpect(status().isOk());
        awaitBudgetAlerts();
        dailyReportService.generateFor(tripId, today().plusDays(1));
        // 80%와 100%를 함께 넘었으면 초과 알림 하나만 만든다(D37).
        assertEquals(0L, count(tripId, "trip:" + tripId + ":budget:v1:threshold:80"));
        assertEquals(1L, count(tripId, "trip:" + tripId + ":budget:v1:threshold:100"));
        assertEquals(6, types(tripId).size());
    }

    @Test
    void budgetExceededRequiresSpendingStrictlyAboveBudget() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertExpense(tripId, null, "food", 50_000, today().minusDays(1));

        // 지출 == 예산(50000)이면 80% 알림만 만들고 초과 알림은 만들지 않는다.
        dailyReportService.generateFor(tripId, today().minusDays(1));
        assertEquals(0L, count(tripId, "trip:" + tripId + ":budget:v0:threshold:100"));
        assertEquals(1L, count(tripId, "trip:" + tripId + ":budget:v0:threshold:80"));

        // 지출 > 예산이 되면 초과 알림을 만든다.
        insertExpense(tripId, null, "food", 1, today());
        dailyReportService.generateFor(tripId, today());
        assertEquals(1L, count(tripId, "trip:" + tripId + ":budget:v0:threshold:100"));
    }

    @Test
    void disabledTypesAreNotCreated() throws Exception {
        mockMvc.perform(put("/api/v1/users/me/notification-preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":false,\"budget80Enabled\":false,"
                                + "\"budgetExceededEnabled\":true,\"dailyTargetExceededEnabled\":false,\"webPushEnabled\":false}"))
                .andExpect(status().isOk());
        long tripId = insertTrip(userId, today(), today());
        insertExpense(tripId, null, "food", 60_000, today());

        dailyReportService.generateFor(tripId, today());

        assertEquals(List.of("BUDGET_EXCEEDED"), types(tripId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE trip_id = ?", Long.class, tripId), "report is still saved");
    }

    @Test
    void feedPaginatesWithCursorAndReadIsIdempotent() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(2), today().plusDays(2));
        insertExpense(tripId, null, "food", 45_000, today());
        dailyReportService.generateFor(tripId, today());
        dailyReportService.generateFor(tripId, today().minusDays(1));
        assertEquals(4, types(tripId).size());

        String first = mockMvc.perform(get("/api/v1/notifications").param("limit", "3")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String cursor = JsonPath.read(first, "$.nextCursor");
        String newestId = JsonPath.read(first, "$.items[0].id");
        mockMvc.perform(get("/api/v1/notifications").param("limit", "3").param("cursor", cursor)
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.nextCursor").isEmpty())
                .andExpect(jsonPath("$.unreadCount").value(4));

        String readAt = JsonPath.read(mockMvc.perform(patch("/api/v1/notifications/" + newestId + "/read")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString(), "$.readAt");
        mockMvc.perform(patch("/api/v1/notifications/" + newestId + "/read").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readAt").value(readAt));
        mockMvc.perform(get("/api/v1/notifications").param("unreadOnly", "true")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.unreadCount").value(3));
        mockMvc.perform(get("/api/v1/notifications/" + newestId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(newestId));

        mockMvc.perform(get("/api/v1/notifications/" + newestId).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/api/v1/notifications/" + newestId + "/read").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.unreadCount").value(0));
        mockMvc.perform(get("/api/v1/notifications").param("cursor", "%%%").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get("/api/v1/notifications").param("limit", "0").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/notifications"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void preferencesDefaultValidateAndPersist() throws Exception {
        String path = "/api/v1/users/me/notification-preferences";
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyReportInAppEnabled").value(true))
                .andExpect(jsonPath("$.budget80Enabled").value(true))
                .andExpect(jsonPath("$.budgetExceededEnabled").value(true))
                .andExpect(jsonPath("$.dailyTargetExceededEnabled").value(true))
                .andExpect(jsonPath("$.webPushEnabled").value(false))
                .andExpect(jsonPath("$.timeZone").value("Asia/Seoul"));

        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":true,\"budget80Enabled\":\"yes\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors", hasSize(4)))
                .andExpect(jsonPath("$.errors[?(@.field == 'webPushEnabled')].code").value("REQUIRED"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":true,\"budget80Enabled\":true,"
                                + "\"budgetExceededEnabled\":true,\"dailyTargetExceededEnabled\":true,"
                                + "\"webPushEnabled\":false,\"timeZone\":\"UTC\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("timeZone"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":false,\"budget80Enabled\":true,"
                                + "\"budgetExceededEnabled\":false,\"dailyTargetExceededEnabled\":true,"
                                + "\"webPushEnabled\":false,\"timeZone\":\"Asia/Seoul\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyReportInAppEnabled").value(false));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":false,\"budget80Enabled\":true,"
                                + "\"budgetExceededEnabled\":false,\"dailyTargetExceededEnabled\":false,"
                                + "\"webPushEnabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webPushEnabled").value(true))
                .andExpect(jsonPath("$.timeZone").value("Asia/Seoul"));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.dailyReportInAppEnabled").value(false))
                .andExpect(jsonPath("$.budget80Enabled").value(true))
                .andExpect(jsonPath("$.budgetExceededEnabled").value(false))
                .andExpect(jsonPath("$.dailyTargetExceededEnabled").value(false))
                .andExpect(jsonPath("$.webPushEnabled").value(true));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.dailyReportInAppEnabled").value(true))
                .andExpect(jsonPath("$.webPushEnabled").value(false));
    }

    private List<String> types(long tripId) {
        return jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE trip_id = ? ORDER BY CAST(type AS CHAR), id", String.class, tripId);
    }

    private long count(long tripId, String dedupeKey) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE trip_id = ? AND dedupe_key = ?", Long.class, tripId, dedupeKey);
    }
}
