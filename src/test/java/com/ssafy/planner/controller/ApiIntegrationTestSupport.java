package com.ssafy.planner.controller;

import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.security.JwtService;
import com.ssafy.planner.security.SecretDigests;
import com.ssafy.planner.service.BudgetAlertService;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 로컬 DB(local 개발 DB)에 대해 API 계약을 확인하는 통합 테스트 공통 준비.
 * 테스트가 만든 사용자와 그 하위 데이터는 끝나면 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class ApiIntegrationTestSupport {
    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private AuthRepository authRepository;

    @Autowired
    private SecretDigests secretDigests;

    @Autowired
    private BudgetAlertService budgetAlertService;

    protected long userId;
    protected long otherUserId;
    protected String bearer;
    protected String otherBearer;

    @BeforeEach
    void createUsers() {
        userId = insertUser();
        otherUserId = insertUser();
        bearer = bearerFor(userId);
        otherBearer = bearerFor(otherUserId);
    }

    /** 로그인처럼 세션 행을 만들고 그 세션의 액세스 토큰을 발급한다. */
    protected String bearerFor(long id) {
        UUID sessionId = UUID.randomUUID();
        Instant now = Instant.now();
        authRepository.createRefreshSession(
                id, secretDigests.refreshTokenHash(sessionId.toString()), sessionId, now, now.plusSeconds(3600));
        return "Bearer " + jwtService.issue(new UserAccount(id, "it", "x", "it", false), sessionId).value();
    }

    @AfterEach
    void cleanUp() throws Exception {
        awaitBudgetAlerts();
        List<Long> ids = List.copyOf(createdUsers);
        createdUsers.clear();
        // 멤버(결정 D48)가 남의 여행에 만든 행이 있으므로 여행 기준으로도 지우고, 모든 사용자의 하위 행을 먼저 지운다.
        for (long id : ids) {
            String trips = "SELECT id FROM trips WHERE user_id = " + id;
            jdbcTemplate.update("DELETE FROM notification_deliveries WHERE notification_id IN "
                    + "(SELECT id FROM notifications WHERE user_id = ? OR trip_id IN (" + trips + "))", id);
            jdbcTemplate.update("DELETE FROM push_subscriptions WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ? OR trip_id IN (" + trips + ")", id);
            jdbcTemplate.update("DELETE FROM notification_preferences WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM idempotency_operations WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM receipts WHERE user_id = ? OR trip_id IN (" + trips + ")", id);
            jdbcTemplate.update("DELETE FROM ai_summaries WHERE report_id IN "
                    + "(SELECT id FROM reports WHERE trip_id IN (" + trips + "))");
            jdbcTemplate.update("DELETE FROM reports WHERE trip_id IN (" + trips + ")");
            jdbcTemplate.update("DELETE FROM expenses WHERE trip_id IN (" + trips + ")");
            jdbcTemplate.update("DELETE FROM trip_common_budgets WHERE trip_id IN (" + trips + ")");
            jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (" + trips + ")");
            jdbcTemplate.update("DELETE FROM chat_turns WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM chat_conversations WHERE user_id = ? OR trip_id IN (" + trips + ")", id);
            jdbcTemplate.update("DELETE FROM chat_daily_usage WHERE user_id = ?", id);
        }
        for (long id : ids) {
            jdbcTemplate.update("DELETE FROM trips WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM refresh_sessions WHERE user_id = ? ORDER BY id", id);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", id);
        }
    }

    /** 지금까지 커밋된 저장의 예산 알림 판정이 모두 끝날 때까지 기다린다(모든 작업 스레드가 장벽에 모이면 끝난 것). */
    protected void awaitBudgetAlerts() throws Exception {
        ThreadPoolExecutor executor =
                (ThreadPoolExecutor) ReflectionTestUtils.getField(budgetAlertService, "executor");
        CyclicBarrier barrier = new CyclicBarrier(executor.getMaximumPoolSize());
        Future<?> last = null;
        for (int i = 0; i < barrier.getParties(); i++) {
            last = executor.submit(() -> barrier.await(20, TimeUnit.SECONDS));
        }
        last.get(30, TimeUnit.SECONDS);
    }

    /** 이 테스트가 만든 사용자. 끝나면 모두 지운다. */
    private final List<Long> createdUsers = new java.util.ArrayList<>();

    protected long insertUser() {
        String loginId = "it-" + UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                "INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                loginId, "not-a-real-hash", "it", now, now);
        long id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE login_id = ?", Long.class, loginId);
        createdUsers.add(id);
        return id;
    }

    /** 여행에 멤버를 넣는다(결정 D48). */
    protected void insertMember(long tripId, long memberId) {
        jdbcTemplate.update("INSERT INTO trip_members (trip_id, user_id, role, joined_at) VALUES (?, ?, 'EDITOR', ?)",
                tripId, memberId, Timestamp.from(Instant.now()));
    }

    /** 예산 50000(최초 50000) 여행. 시작했으면 최초 계획을 고정한 상태로 만든다. */
    protected long insertTrip(long ownerId, LocalDate startDate, LocalDate endDate) {
        return insertTrip(ownerId, startDate, endDate, 50_000L);
    }

    protected long insertTrip(long ownerId, LocalDate startDate, LocalDate endDate, Long budget) {
        Timestamp now = Timestamp.from(Instant.now());
        String name = "it-" + UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO trips (user_id, name, start_date, end_date, budget, initial_budget,
                                   initial_plan_frozen_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ownerId, name, Date.valueOf(startDate), Date.valueOf(endDate), budget, budget,
                startDate.isAfter(today()) ? null : now, now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM trips WHERE name = ?", Long.class, name);
    }

    protected long insertPlace(long tripId, String name, Long plannedCost) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO trip_places (trip_id, attraction_id, name, planned_cost, created_at, updated_at)
                VALUES (?, NULL, ?, ?, ?, ?)
                """,
                tripId, name, plannedCost, now, now);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM trip_places WHERE trip_id = ? AND name = ?", Long.class, tripId, name);
    }

    /** 서비스처럼 장소 이름 스냅샷(`place_name`)을 함께 저장한다. */
    protected long insertExpense(long tripId, Long tripPlaceId, String category, long amount, LocalDate spentOn) {
        Timestamp now = Timestamp.from(Instant.now());
        String memo = "it-" + UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO expenses (trip_id, trip_place_id, place_name, category, amount, spent_on, memo,
                                      created_at, updated_at)
                VALUES (?, ?, (SELECT p.name FROM trip_places p WHERE p.trip_id = ? AND p.id = ?), ?, ?, ?, ?, ?, ?)
                """,
                tripId, tripPlaceId, tripId, tripPlaceId, category, amount, Date.valueOf(spentOn), memo, now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM expenses WHERE memo = ?", Long.class, memo);
    }

    protected long tripVersion(long tripId) {
        return jdbcTemplate.queryForObject("SELECT data_version FROM trips WHERE id = ?", Long.class, tripId);
    }

    protected static String quoted(long version) {
        return "\"" + version + "\"";
    }

    protected static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Seoul"));
    }
}
