package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.service.DailyReportService;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class ReportApiIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private DailyReportService dailyReportService;

    @Test
    void summaryAggregatesLedgerWithOutsideTripBucketAndRecommendation() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(2));
        long placeA = insertPlace(tripId, "A", null);
        long removed = insertPlace(tripId, "Removed", null);
        jdbcTemplate.update("UPDATE trip_places SET removed_at = NOW() WHERE id = ?", removed);
        insertExpense(tripId, placeA, "food", 3_000, today());
        insertExpense(tripId, null, "lodging", 5_000, today());
        insertExpense(tripId, null, "cafe", 1_000, today().minusDays(1));
        insertExpense(tripId, removed, "shopping", 2_000, today().minusDays(1));
        insertExpense(tripId, null, "food", 700, today().minusDays(10));
        long deleted = insertExpense(tripId, null, "food", 99_000, today());
        jdbcTemplate.update("UPDATE expenses SET deleted_at = NOW(3) WHERE id = ?", deleted);
        String path = "/api/v1/trips/" + tripId + "/reports/summary";

        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOf").value(today().toString()))
                .andExpect(jsonPath("$.currency").value("KRW"))
                .andExpect(jsonPath("$.initialBudget").value(50000))
                .andExpect(jsonPath("$.currentBudget").value(50000))
                .andExpect(jsonPath("$.spentTotal").value(11700))
                .andExpect(jsonPath("$.remaining").value(38300))
                .andExpect(jsonPath("$.spentRate").value(0.234))
                .andExpect(jsonPath("$.initialBudgetDiff").value(-38300))
                .andExpect(jsonPath("$.today.date").value(today().toString()))
                .andExpect(jsonPath("$.today.amount").value(8000))
                .andExpect(jsonPath("$.today.count").value(2))
                .andExpect(jsonPath("$.today.byCategory", hasSize(2)))
                .andExpect(jsonPath("$.today.byCategory[0].category").value("food"))
                .andExpect(jsonPath("$.today.byCategory[1].category").value("lodging"))
                .andExpect(jsonPath("$.byCategory", hasSize(4)))
                .andExpect(jsonPath("$.byCategory[0].category").value("food"))
                .andExpect(jsonPath("$.byCategory[0].amount").value(3700))
                .andExpect(jsonPath("$.byCategory[0].count").value(2))
                .andExpect(jsonPath("$.byCategory[1].category").value("cafe"))
                .andExpect(jsonPath("$.byCategory[2].category").value("shopping"))
                .andExpect(jsonPath("$.byCategory[3].category").value("lodging"))
                .andExpect(jsonPath("$.byPlace", hasSize(4)))
                .andExpect(jsonPath("$.byPlace[0].tripPlaceId").isEmpty())
                .andExpect(jsonPath("$.byPlace[0].commonCostType").value("lodging"))
                .andExpect(jsonPath("$.byPlace[0].amount").value(5000))
                .andExpect(jsonPath("$.byPlace[1].tripPlaceId").value(Long.toString(placeA)))
                .andExpect(jsonPath("$.byPlace[1].commonCostType").isEmpty())
                .andExpect(jsonPath("$.byPlace[1].name").value("A"))
                .andExpect(jsonPath("$.byPlace[2].name").value("Removed"))
                .andExpect(jsonPath("$.byPlace[3].commonCostType").value("etc"))
                .andExpect(jsonPath("$.byPlace[3].amount").value(1700))
                .andExpect(jsonPath("$.byPlace[3].count").value(2))
                .andExpect(jsonPath("$.byDay", hasSize(5)))
                .andExpect(jsonPath("$.byDay[0].date").value(today().minusDays(1).toString()))
                .andExpect(jsonPath("$.byDay[0].outsideTrip").value(false))
                .andExpect(jsonPath("$.byDay[0].amount").value(3000))
                .andExpect(jsonPath("$.byDay[1].amount").value(8000))
                .andExpect(jsonPath("$.byDay[2].amount").value(0))
                .andExpect(jsonPath("$.byDay[3].date").value(today().plusDays(2).toString()))
                .andExpect(jsonPath("$.byDay[4].date").isEmpty())
                .andExpect(jsonPath("$.byDay[4].outsideTrip").value(true))
                .andExpect(jsonPath("$.byDay[4].amount").value(700))
                .andExpect(jsonPath("$.remainingDays").value(3))
                .andExpect(jsonPath("$.dailyRecommendedAmount").value(12766));

        mockMvc.perform(get(path).param("asOf", today().minusDays(5).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.remainingDays").value(4))
                .andExpect(jsonPath("$.today.amount").value(0))
                .andExpect(jsonPath("$.today.byCategory", hasSize(0)))
                .andExpect(jsonPath("$.dailyRecommendedAmount").value(9575));
        mockMvc.perform(get(path).param("asOf", today().plusDays(3).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.remainingDays").value(0))
                .andExpect(jsonPath("$.dailyRecommendedAmount").isEmpty());
        mockMvc.perform(get(path).param("asOf", "2026/01/01").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
    }

    /**
     * BE 리포트와 여행 요약은 방문 장소 수·목록을 만들지 않는다(결정 D29). 방문일이 어제·오늘·내일이어도
     * 응답과 저장 스냅샷이 같고, 방문일은 장소 응답에만 그대로(미래 포함) 나온다.
     */
    @Test
    void visitDatesNeverAffectReportsOrTripSummary() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long[] places = {insertPlace(tripId, "Yesterday", null), insertPlace(tripId, "Today", null),
                insertPlace(tripId, "Tomorrow", null)};
        insertExpense(tripId, places[0], "food", 1_000, today());
        String trip = "/api/v1/trips/" + tripId;
        String summaryBefore = body(trip + "/reports/summary");

        for (int i = 0; i < places.length; i++) {
            String visitedOn = today().plusDays(i - 1).toString();
            mockMvc.perform(patch(trip + "/places/" + places[i])
                            .header(HttpHeaders.AUTHORIZATION, bearer)
                            .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"visitedOn\":\"" + visitedOn + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.visitedOn").value(visitedOn));
        }

        assertEquals(summaryBefore, body(trip + "/reports/summary"));
        assertFalse(body(trip).contains("visit"));
        assertTrue(dailyReportService.generateFor(tripId, today()));
        mockMvc.perform(post(trip + "/complete").header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());
        String reports = body(trip + "/reports");
        assertEquals(2, JsonPath.<Integer>read(reports, "$.totalElements"));
        assertFalse(reports.contains("visit"));
    }

    private String body(String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void nullBudgetSummaryHasNullDerivedValues() throws Exception {
        long tripId = insertTrip(userId, today(), today(), null);
        insertExpense(tripId, null, "etc", 1_000, today());

        mockMvc.perform(get("/api/v1/trips/" + tripId + "/reports/summary").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.initialBudget").isEmpty())
                .andExpect(jsonPath("$.currentBudget").isEmpty())
                .andExpect(jsonPath("$.remaining").isEmpty())
                .andExpect(jsonPath("$.spentRate").isEmpty())
                .andExpect(jsonPath("$.initialBudgetDiff").isEmpty())
                .andExpect(jsonPath("$.dailyRecommendedAmount").isEmpty())
                .andExpect(jsonPath("$.remainingDays").value(1));
    }

    @Test
    void dailyReportIsGeneratedOnceAndListedInHistory() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertExpense(tripId, null, "food", 4_000, today());

        assertTrue(dailyReportService.generateFor(tripId, today()));
        assertFalse(dailyReportService.generateFor(tripId, today()), "same date is not generated again");
        assertFalse(dailyReportService.generateFor(tripId, today().plusDays(5)), "outside the trip period");
        assertTrue(dailyReportService.generateFor(tripId, today().minusDays(1)));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE trip_id = ?", Long.class, tripId));

        String base = "/api/v1/trips/" + tripId + "/reports";
        mockMvc.perform(get(base + "/daily").param("date", today().toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("daily"))
                .andExpect(jsonPath("$.reportDate").value(today().toString()))
                .andExpect(jsonPath("$.sourceVersion").value(tripVersion(tripId)))
                .andExpect(jsonPath("$.numericSnapshot.asOf").value(today().toString()))
                .andExpect(jsonPath("$.numericSnapshot.spentTotal").value(4000))
                .andExpect(jsonPath("$.numericSnapshot.today.amount").value(4000))
                .andExpect(jsonPath("$.numericSnapshot.remainingDays").value(2))
                .andExpect(jsonPath("$.generatedAt").isNotEmpty());
        mockMvc.perform(get(base + "/daily").param("date", today().plusDays(1).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(base + "/daily").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(base + "/daily").param("date", today().toString())
                        .header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());

        mockMvc.perform(get(base).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].reportDate").value(today().toString()))
                .andExpect(jsonPath("$.items[1].reportDate").value(today().minusDays(1).toString()));
        mockMvc.perform(get(base).param("kind", "final").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.totalElements").value(0));
        mockMvc.perform(get(base).param("kind", "weekly").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get(base).param("page", "-1").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PAGE"));
    }

    @Test
    void completingTripCreatesFinalReportOnce() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(2), today());
        insertExpense(tripId, null, "food", 7_000, today().minusDays(1));
        String trip = "/api/v1/trips/" + tripId;
        String reports = trip + "/reports";

        mockMvc.perform(post(trip + "/complete").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        long completedVersion = tripVersion(tripId);
        mockMvc.perform(get(reports).param("kind", "final").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("final"))
                .andExpect(jsonPath("$.items[0].reportDate").value(today().toString()))
                .andExpect(jsonPath("$.items[0].sourceVersion").value(completedVersion))
                .andExpect(jsonPath("$.items[0].numericSnapshot.asOf").value(today().toString()))
                .andExpect(jsonPath("$.items[0].numericSnapshot.spentTotal").value(7000));

        // 이미 완료된 여행의 반복 완료는 리포트를 바꾸지 않는다.
        String before = body(reports + "?kind=final");
        mockMvc.perform(post(trip + "/complete").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        assertEquals(before, body(reports + "?kind=final"));
    }

    /** 사용성 시험 1번 재현(결정 D39): 30,000원으로 결산하고 재개해 90,000원을 더 쓴 뒤 다시 결산한다. */
    @Test
    void completingReopenedTripReplacesFinalReport() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(2), today(), 100_000L);
        String trip = "/api/v1/trips/" + tripId;
        String finalReports = trip + "/reports?kind=final";
        createExpense(tripId, 30_000);
        assertTrue(dailyReportService.generateFor(tripId, today()));
        String dailyBefore = body(trip + "/reports?kind=daily");
        complete(tripId, "first");
        // 처음 결산이 어제였던 상태로 만든다.
        jdbcTemplate.update(
                "UPDATE reports SET report_date = ? WHERE trip_id = ? AND kind = 'final'",
                java.sql.Date.valueOf(today().minusDays(1)), tripId);
        String first = body(finalReports);
        assertEquals(30_000, JsonPath.<Integer>read(first, "$.items[0].numericSnapshot.spentTotal"));

        mockMvc.perform(post(trip + "/reopen").header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());
        createExpense(tripId, 90_000);
        assertEquals(first, body(finalReports), "kept until the trip is completed again");
        complete(tripId, "second");

        String second = body(finalReports);
        assertEquals(1, JsonPath.<Integer>read(second, "$.totalElements"));
        assertEquals(JsonPath.<String>read(first, "$.items[0].id"), JsonPath.<String>read(second, "$.items[0].id"));
        assertEquals(today().toString(), JsonPath.read(second, "$.items[0].reportDate"));
        assertEquals(tripVersion(tripId), JsonPath.<Integer>read(second, "$.items[0].sourceVersion").longValue());
        assertEquals(today().toString(), JsonPath.read(second, "$.items[0].numericSnapshot.asOf"));
        assertEquals(120_000, JsonPath.<Integer>read(second, "$.items[0].numericSnapshot.spentTotal"));
        assertEquals(20_000, JsonPath.<Integer>read(second, "$.items[0].numericSnapshot.initialBudgetDiff"));

        // 같은 요청을 다시 보내도 그대로이고, 일일 리포트와 그 알림도 바뀌지 않는다.
        complete(tripId, "second");
        assertEquals(second, body(finalReports));
        assertEquals(dailyBefore, body(trip + "/reports?kind=daily"));
        assertEquals(1L, jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notifications n JOIN reports r ON r.id = n.report_id
                WHERE n.trip_id = ? AND n.type = 'DAILY_REPORT' AND r.kind = 'daily'
                """, Long.class, tripId));
    }

    @Test
    void concurrentCompletionsAfterReopenKeepOneUpdatedFinalReport() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        complete(tripId, "first");
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/reopen").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        insertExpense(tripId, null, "food", 9_000, today());
        long reopenedVersion = tripVersion(tripId);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService clients = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String key = "concurrent-" + i;
                results.add(clients.submit(() -> {
                    start.await();
                    complete(tripId, key);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        } finally {
            clients.shutdownNow();
        }
        String reports = body("/api/v1/trips/" + tripId + "/reports?kind=final");
        assertEquals(1, JsonPath.<Integer>read(reports, "$.totalElements"));
        assertEquals(9_000, JsonPath.<Integer>read(reports, "$.items[0].numericSnapshot.spentTotal"));
        assertEquals(reopenedVersion + 1, tripVersion(tripId), "only one request completed the trip");
        assertEquals(reopenedVersion + 1,
                JsonPath.<Integer>read(reports, "$.items[0].sourceVersion").longValue());
    }

    /** 갱신한 final 리포트를 브라우저가 HTTP 캐시에서 옛 값으로 읽지 않는다. */
    @Test
    void reportsAreNotCachedByTheBrowser() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/reports").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private void complete(long tripId, String key) throws Exception {
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    private void createExpense(long tripId, long amount) throws Exception {
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/expenses")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":" + amount
                                + ",\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isCreated());
        awaitBudgetAlerts();
    }

    @Test
    void rejectedCompletionCreatesNoFinalReport() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(2));

        mockMvc.perform(post("/api/v1/trips/" + tripId + "/complete").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_NOT_STARTED"));
        mockMvc.perform(post("/api/v1/trips/" + tripId + "/complete").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE trip_id = ?", Long.class, tripId));
    }

    @Test
    void completedAndDeletedTripsAreSkippedOrHidden() throws Exception {
        long completed = insertTrip(userId, today().minusDays(1), today());
        jdbcTemplate.update("UPDATE trips SET completed_at = NOW() WHERE id = ?", completed);
        assertFalse(dailyReportService.generateFor(completed, today()));

        long deleted = insertTrip(userId, today().minusDays(1), today());
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", deleted);
        assertFalse(dailyReportService.generateFor(deleted, today()));
        mockMvc.perform(get("/api/v1/trips/" + deleted + "/reports/summary").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips/" + deleted + "/reports").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
    }
}
