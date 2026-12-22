package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.repository.NotificationRepository;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.service.DailyReportService;
import com.ssafy.planner.service.ExpenseService;
import com.ssafy.planner.service.ReportCalculator;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 지출 저장·예산 변경 직후의 예산 알림(결정 D37). 기본 여행 예산은 50,000원이다. */
class BudgetAlertIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private DailyReportService dailyReportService;

    @Autowired
    private ExpenseService expenseService;

    @Autowired
    private TripRepository tripRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoSpyBean
    private ReportCalculator calculator;

    @MockitoSpyBean
    private NotificationRepository notificationRepository;

    @Test
    void alertsFollowEachThresholdOnceAndNightlyBatchAddsOnlyTheReport() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));

        create(tripId, 39_999, today().minusDays(1));
        assertEquals(List.of(), alerts(tripId));
        create(tripId, 1, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId));
        create(tripId, 10_000, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId), "spent == budget is not exceeded");
        create(tripId, 1, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT", "BUDGET_EXCEEDED"), alerts(tripId));
        create(tripId, 1, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT", "BUDGET_EXCEEDED"), alerts(tripId));

        assertTrue(dailyReportService.generateFor(tripId, today()));
        assertEquals(List.of("BUDGET_80_PERCENT", "BUDGET_EXCEEDED", "DAILY_REPORT"), alerts(tripId));

        // 리포트가 없는 즉시 알림은 reportId 키가 null로 나간다.
        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].reportId").value(hasItem((Object) null)))
                .andExpect(jsonPath("$.items[?(@.type == 'BUDGET_80_PERCENT')].payload.spentAmount").value(40_000));
    }

    @Test
    void crossingBothThresholdsSendsOnlyExceededEvenAfterSpendingDrops() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String expense = create(tripId, 60_000, today().minusDays(1));
        assertEquals(List.of("BUDGET_EXCEEDED"), alerts(tripId));

        mockMvc.perform(delete(expense).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isNoContent());
        create(tripId, 45_000, today().minusDays(1));
        dailyReportService.generateFor(tripId, today());
        assertEquals(List.of("BUDGET_EXCEEDED", "DAILY_REPORT"), alerts(tripId), "no 80% after exceeded");
    }

    @Test
    void dailyTargetIsCheckedOnlyForTodaysExpenseDuringTheTrip() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        // 남은 2일. 오늘 지출 전 권장액 50,000 / 2 = 25,000
        create(tripId, 20_000, today());
        assertEquals(List.of(), alerts(tripId));
        // 어제 지출로 권장액이 19,999로 내려가 오늘 지출이 넘게 돼도 저장 직후에는 알리지 않는다.
        create(tripId, 10_001, today().minusDays(1));
        assertEquals(List.of(), alerts(tripId));
        create(tripId, 1, today());
        assertEquals(List.of("DAILY_TARGET_EXCEEDED"), alerts(tripId));
        create(tripId, 1, today());
        dailyReportService.generateFor(tripId, today());
        assertEquals(List.of("DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), alerts(tripId));

        // 시작 전·종료 후에는 전체 예산만 판정한다.
        long upcoming = insertTrip(userId, today().plusDays(1), today().plusDays(1));
        create(upcoming, 45_000, today());
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(upcoming));
        long ended = insertTrip(userId, today().minusDays(3), today().minusDays(1));
        create(ended, 60_000, today());
        assertEquals(List.of("BUDGET_EXCEEDED"), alerts(ended));
    }

    @Test
    void updateIsCheckedOnlyWhenSpendingGrows() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String expense = create(tripId, 30_000, today().minusDays(1));
        clearInvocations(calculator);
        update(expense, 0, "{\"memo\":\"lunch\"}");
        update(expense, 1, "{\"amount\":29000}");
        verify(calculator, never()).summarize(any(), any());

        // 오늘로 옮기면 오늘 29,000 > 오늘 지출 전 권장액 25,000
        update(expense, 2, "{\"spentOn\":\"" + today() + "\"}");
        assertEquals(List.of("DAILY_TARGET_EXCEEDED"), alerts(tripId));
        update(expense, 3, "{\"amount\":40000}");
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_TARGET_EXCEEDED"), alerts(tripId));
    }

    /** 사용성 시험 5번 재현(결정 D40): 홈이 안내한 하루 100,000원 안에서 쓰면 알리지 않는다. */
    @Test
    void dailyTargetIsComparedWithAllowanceBeforeTodaysSpending() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(2), 300_000L);
        String expense = create(tripId, 80_000, today());
        assertEquals(List.of(), alerts(tripId));
        update(expense, 0, "{\"amount\":100000}");
        assertEquals(List.of(), alerts(tripId), "spent == target is not exceeded");
        update(expense, 1, "{\"amount\":100001}");
        assertEquals(List.of("DAILY_TARGET_EXCEEDED"), alerts(tripId));
        assertEquals("오늘 사용액 100,001원 · 권장액 100,000원", dailyTargetBody(tripId));
        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items[0].payload.spentAmount").value(100_001))
                .andExpect(jsonPath("$.items[0].payload.recommendedAmount").value(100_000));
        // 홈이 쓰는 값은 지금 남은 돈 기준 그대로다.
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/reports/summary").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.dailyRecommendedAmount").value(66_666));

        // 지우고 다시 넘거나 밤 11시가 돼도 같은 날에는 한 번만 알린다.
        mockMvc.perform(delete(expense).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"2\""))
                .andExpect(status().isNoContent());
        create(tripId, 150_000, today());
        dailyReportService.generateFor(tripId, today());
        assertEquals(List.of("DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), alerts(tripId));
    }

    @Test
    void nightlyBatchUsesTheSameDailyTarget() throws Exception {
        long within = insertTrip(userId, today(), today().plusDays(2), 300_000L);
        insertExpense(within, null, "food", 100_000, today());
        dailyReportService.generateFor(within, today());
        assertEquals(List.of("DAILY_REPORT"), alerts(within));

        long over = insertTrip(userId, today(), today().plusDays(2), 300_000L);
        insertExpense(over, null, "food", 100_001, today());
        dailyReportService.generateFor(over, today());
        assertEquals(List.of("DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), alerts(over));
        assertEquals("오늘 사용액 100,001원 · 권장액 100,000원", dailyTargetBody(over));
    }

    @Test
    void zeroOrMissingDailyTargetIsNeverAlerted() throws Exception {
        long spentAll = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertExpense(spentAll, null, "food", 50_000, today().minusDays(1));
        create(spentAll, 1_000, today());
        dailyReportService.generateFor(spentAll, today());
        assertEquals(List.of("BUDGET_EXCEEDED", "DAILY_REPORT"), alerts(spentAll));

        for (Long budget : new Long[] {null, 0L, 1L}) {
            // 1원은 이틀로 나누면 버림으로 0원이다.
            long tripId = insertTrip(userId, today(), today().plusDays(1), budget);
            create(tripId, 1, today());
            dailyReportService.generateFor(tripId, today());
            assertFalse(alerts(tripId).contains("DAILY_TARGET_EXCEEDED"), "budget " + budget);
        }
    }

    /** 앞선 지출은 여행 시작 전이라도 빼고, 기준일 뒤의 지출은 빼지 않는다. */
    @Test
    void dailyTargetSubtractsOnlyEarlierSpending() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1), 300_000L);
        insertExpense(tripId, null, "food", 60_000, today().minusDays(5));
        insertExpense(tripId, null, "food", 80_001, today().minusDays(1));
        insertExpense(tripId, null, "food", 30_000, today());
        // 어제: (300,000 - 60,000) / 3 = 80,000
        dailyReportService.generateFor(tripId, today().minusDays(1));
        assertEquals(List.of("DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), alerts(tripId));
        assertEquals("오늘 사용액 80,001원 · 권장액 80,000원", dailyTargetBody(tripId));
    }

    @Test
    void dailyTargetUsesTheBudgetChangedOnTheSameDay() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1), 200_000L);
        create(tripId, 60_000, today());
        putBudget(tripId, "100000", "null");
        assertEquals(List.of(), alerts(tripId), "daily target is not checked for budget changes");
        create(tripId, 1, today());
        assertEquals(List.of("DAILY_TARGET_EXCEEDED"), alerts(tripId));
        assertEquals("오늘 사용액 60,001원 · 권장액 50,000원", dailyTargetBody(tripId));
    }

    @Test
    void confirmedReceiptIsChecked() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String storageKey = "it/" + UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO receipts (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status,
                                      uploaded_at, image_expires_at)
                VALUES (?, ?, ?, 'image/png', 10, ?, 'REVIEW_REQUIRED', ?, ?)
                """,
                userId, tripId, storageKey, new byte[32], now, now);
        long receiptId = jdbcTemplate.queryForObject(
                "SELECT id FROM receipts WHERE storage_key = ?", Long.class, storageKey);

        postJson("/api/v1/trips/" + tripId + "/receipts/" + receiptId + "/confirm", UUID.randomUUID().toString(),
                expenseJson(45_000, today().minusDays(1))).andExpect(status().isCreated());
        awaitBudgetAlerts();
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId));
    }

    @Test
    void budgetChangeIsCheckedPerBudgetVersion() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        create(tripId, 30_000, today());
        jdbcTemplate.update("DELETE FROM notifications WHERE trip_id = ?", tripId);

        putBudget(tripId, "20000", "1000");
        assertEquals(List.of("BUDGET_EXCEEDED"), alerts(tripId), "daily target is not checked for budget changes");
        // 공통 비용만 바뀌면 새 임계 사이클이 아니다.
        putBudget(tripId, "20000", "2000");
        assertEquals(List.of("BUDGET_EXCEEDED"), alerts(tripId));
        putBudget(tripId, "100000", "2000");
        putBudget(tripId, "0", "2000");
        putBudget(tripId, "null", "2000");
        assertEquals(List.of("BUDGET_EXCEEDED"), alerts(tripId));
    }

    @Test
    void concurrentExpensesAndNightlyBatchCreateEachAlertOnce() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService clients = Executors.newFixedThreadPool(5);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(clients.submit(() -> {
                    start.await();
                    return postJson("/api/v1/trips/" + tripId + "/expenses", UUID.randomUUID().toString(),
                            expenseJson(60_000, today())).andExpect(status().isCreated());
                }));
            }
            results.add(clients.submit(() -> {
                start.await();
                return dailyReportService.generateFor(tripId, today());
            }));
            start.countDown();
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        } finally {
            clients.shutdownNow();
        }
        awaitBudgetAlerts();
        assertEquals(List.of("BUDGET_EXCEEDED", "DAILY_REPORT", "DAILY_TARGET_EXCEEDED"), alerts(tripId));
    }

    @Test
    void idempotentReplayIsNotCheckedAgain() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String path = "/api/v1/trips/" + tripId + "/expenses";
        String key = UUID.randomUUID().toString();
        postJson(path, key, expenseJson(45_000, today().minusDays(1))).andExpect(status().isCreated());
        awaitBudgetAlerts();
        clearInvocations(calculator);

        postJson(path, key, expenseJson(45_000, today().minusDays(1)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        awaitBudgetAlerts();
        verify(calculator, never()).summarize(any(), any());
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId));
    }

    @Test
    void disabledTypesAreSkipped() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        putPreferences(false, false, false);
        create(tripId, 60_000, today());
        assertEquals(List.of(), alerts(tripId));

        // 초과 알림만 끈 사용자는 초과 상태에서도 켜 둔 80% 알림을 받는다.
        putPreferences(true, false, false);
        create(tripId, 1, today());
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId));
    }

    /** 배포 전에 밤 11시 배치가 이미 80%를 알린 여행. */
    @Test
    void alertSentBeforeDeploymentIsNotRepeated() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertExpense(tripId, null, "food", 42_000, today().minusDays(1));
        dailyReportService.generateFor(tripId, today().minusDays(1));
        List<String> before = alerts(tripId);
        assertTrue(before.contains("BUDGET_80_PERCENT"));

        create(tripId, 1_000, today());
        assertEquals(before, alerts(tripId));
    }

    @Test
    void rolledBackExpenseIsNotChecked() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            expenseService.insertValidated(
                    tripRepository.lockActiveTripById(tripId).orElseThrow(),
                    userId,
                    new ExpenseService.ExpenseInput(null, "food", 60_000, today(), ""),
                    null);
            status.setRollbackOnly();
        });
        awaitBudgetAlerts();
        verify(calculator, never()).summarize(any(), any());
        assertEquals(List.of(), alerts(tripId));
    }

    @Test
    void everyMemberGetsTripAlertsWithOwnPreferencesAndOwnKeys() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long member = insertUser();
        long quiet = insertUser();
        insertMember(tripId, member);
        insertMember(tripId, quiet);
        putPreferences(bearerFor(quiet), false, false, false, false);

        create(tripId, 45_000, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT"), alertsOf(tripId, userId));
        assertEquals(List.of("BUDGET_80_PERCENT"), alertsOf(tripId, member));
        assertEquals(List.of(), alertsOf(tripId, quiet), "each member's own preferences");

        assertTrue(dailyReportService.generateFor(tripId, today()));
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT"), alertsOf(tripId, userId));
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT"), alertsOf(tripId, member));
        assertEquals(List.of(), alertsOf(tripId, quiet));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT dedupe_key) FROM notifications WHERE trip_id = ?", Long.class, tripId),
                "same keys, one row per person");
    }

    @Test
    void oneMembersFailureDoesNotBlockOtherMembersOrTheNightlyReport() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long broken = insertUser();
        long member = insertUser();
        insertMember(tripId, broken);
        insertMember(tripId, member);
        doThrow(new QueryTimeoutException("it")).when(notificationRepository).findPreferences(broken);

        create(tripId, 45_000, today().minusDays(1));
        assertEquals(List.of("BUDGET_80_PERCENT"), alertsOf(tripId, userId));
        assertEquals(List.of("BUDGET_80_PERCENT"), alertsOf(tripId, member));
        assertEquals(List.of(), alertsOf(tripId, broken));

        assertTrue(dailyReportService.generateFor(tripId, today()));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE trip_id = ? AND kind = 'daily'", Long.class, tripId));
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT"), alertsOf(tripId, userId));
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT"), alertsOf(tripId, member));
        assertEquals(List.of(), alertsOf(tripId, broken));
    }

    @Test
    void failedCheckKeepsExpenseAndNightlyBatchCatchesUp() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        doThrow(new QueryTimeoutException("it")).doCallRealMethod().when(notificationRepository)
                .insertIfAbsent(anyLong(), anyLong(), any(), anyString(), anyString(), anyString(), anyString(),
                        anyString(), any());

        create(tripId, 45_000, today().minusDays(1));
        assertEquals(List.of(), alerts(tripId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expenses WHERE trip_id = ?", Long.class, tripId));

        dailyReportService.generateFor(tripId, today());
        assertEquals(List.of("BUDGET_80_PERCENT", "DAILY_REPORT"), alerts(tripId));
    }

    @Test
    void slowCheckDoesNotDelaySaving() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            release.await(20, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(calculator).summarize(any(), any());
        try {
            postJson("/api/v1/trips/" + tripId + "/expenses", UUID.randomUUID().toString(),
                    expenseJson(45_000, today().minusDays(1))).andExpect(status().isCreated());
            assertEquals(1L, release.getCount(), "saved while the check is still blocked");
            assertEquals(List.of(), alerts(tripId));
        } finally {
            release.countDown();
        }
        awaitBudgetAlerts();
        assertEquals(List.of("BUDGET_80_PERCENT"), alerts(tripId));
    }

    private String create(long tripId, long amount, LocalDate spentOn) throws Exception {
        String location = postJson("/api/v1/trips/" + tripId + "/expenses", UUID.randomUUID().toString(),
                expenseJson(amount, spentOn))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        awaitBudgetAlerts();
        return location;
    }

    private void update(String path, long version, String body) throws Exception {
        mockMvc.perform(patch(path)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, quoted(version))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
        awaitBudgetAlerts();
    }

    private void putBudget(long tripId, String budget, String transport) throws Exception {
        mockMvc.perform(put("/api/v1/trips/" + tripId + "/budget")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"budget\":" + budget + ",\"commonCosts\":{\"transport\":" + transport
                                + ",\"lodging\":null,\"etc\":null}}"))
                .andExpect(status().isOk());
        awaitBudgetAlerts();
    }

    private void putPreferences(boolean budget80, boolean exceeded, boolean dailyTarget) throws Exception {
        putPreferences(bearer, true, budget80, exceeded, dailyTarget);
    }

    private void putPreferences(String token, boolean dailyReport, boolean budget80, boolean exceeded,
            boolean dailyTarget) throws Exception {
        mockMvc.perform(put("/api/v1/users/me/notification-preferences")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":" + dailyReport + ",\"budget80Enabled\":" + budget80
                                + ",\"budgetExceededEnabled\":" + exceeded
                                + ",\"dailyTargetExceededEnabled\":" + dailyTarget + ",\"webPushEnabled\":false}"))
                .andExpect(status().isOk());
    }

    private ResultActions postJson(String path, String key, String body) throws Exception {
        return mockMvc.perform(post(path)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String expenseJson(long amount, LocalDate spentOn) {
        return "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":" + amount
                + ",\"spentOn\":\"" + spentOn + "\"}";
    }

    private String dailyTargetBody(long tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT body FROM notifications WHERE trip_id = ? AND type = 'DAILY_TARGET_EXCEEDED'",
                String.class, tripId);
    }

    private List<String> alertsOf(long tripId, long recipient) {
        return jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE trip_id = ? AND user_id = ? ORDER BY CAST(type AS CHAR), id",
                String.class, tripId, recipient);
    }

    private List<String> alerts(long tripId) {
        return jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE trip_id = ? ORDER BY CAST(type AS CHAR), id",
                String.class, tripId);
    }
}
