package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.external.ReceiptOcrClient;
import com.ssafy.planner.external.WebPushMockServer;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.security.SecretDigests;
import com.ssafy.planner.service.DailyReportService;
import com.ssafy.planner.service.ReceiptRetentionService;
import com.ssafy.planner.service.WebPushDispatcher;

import jakarta.servlet.http.Cookie;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 회원 탈퇴(결정 D38): 모든 표의 물리 삭제, 세션 거절, 시도 제한, 동시에 일어나는 쓰기·OCR·푸시, 재가입. */
@TestPropertySource(properties = {
    "ssafy.auth.allowed-origins=https://app.example.com",
    "ssafy.auth.login-max-attempts=3",
    "ssafy.web-push.enabled=true",
    "ssafy.web-push.vapid-subject=mailto:it@example.com",
    "ssafy.web-push.retry-scheduler-enabled=false",
    "ssafy.web-push.allow-insecure-endpoints=true",
    "ssafy.web-push.allowed-endpoint-hosts=127.0.0.1"
})
class AccountWithdrawalIntegrationTest extends ApiIntegrationTestSupport {
    private static final String PASSWORD = "correct-password";
    private static final String WITHDRAWAL = "/api/v1/users/me/withdrawal";
    private static final WebPushMockServer PUSH_SERVICE;
    private static final WebPushMockServer.VapidKeys VAPID;
    /** OCR 공급자를 부르는 순간에 실행할 일. */
    private static volatile Runnable duringOcr = () -> { };

    static {
        try {
            PUSH_SERVICE = new WebPushMockServer();
            VAPID = WebPushMockServer.generateVapidKeys();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    /**
     * 사용자와 연결된 표와 그 사용자의 행을 고르는 조건(모든 {@code ?}에 사용자 ID). 내가 만든 여행에 멤버가 만든 행도
     * 내 행으로 본다(결정 D48).
     */
    private static final Map<String, String> PERSONAL_TABLES = personalTables();

    private static Map<String, String> personalTables() {
        String ownTrips = "trip_id IN (SELECT id FROM trips WHERE user_id = ?)";
        Map<String, String> tables = new TreeMap<>();
        tables.put("users", "id = ?");
        tables.put("refresh_sessions", "user_id = ?");
        tables.put("trips", "user_id = ?");
        tables.put("trip_places", ownTrips);
        tables.put("trip_common_budgets", ownTrips);
        tables.put("expenses", ownTrips);
        tables.put("reports", ownTrips);
        tables.put("ai_summaries", "report_id IN (SELECT id FROM reports WHERE " + ownTrips + ")");
        tables.put("receipts", "user_id = ? OR " + ownTrips);
        tables.put("notifications", "user_id = ? OR " + ownTrips);
        tables.put("notification_preferences", "user_id = ?");
        tables.put("notification_deliveries",
                "notification_id IN (SELECT id FROM notifications WHERE user_id = ? OR " + ownTrips + ")");
        tables.put("push_subscriptions", "user_id = ?");
        tables.put("idempotency_operations", "user_id = ?");
        tables.put("chat_conversations", "user_id = ? OR " + ownTrips);
        tables.put("trip_members", "user_id = ? OR " + ownTrips);
        tables.put("trip_invitations", "invitee_user_id = ? OR " + ownTrips);
        tables.put("chat_turns", "user_id = ?");
        tables.put("chat_merge_conversations", "user_id = ?");
        tables.put("chat_merge_turns", "turn_id IN (SELECT id FROM chat_turns WHERE user_id = ?)");
        tables.put("chat_daily_usage", "user_id = ?");
        return tables;
    }

    /** 사용자와 연결되지 않은 표. auth_login_rate_limits는 해시 키라 따로 확인한다. */
    private static final Set<String> OTHER_TABLES = Set.of(
            "regions", "place_types", "attractions", "attraction_sync_state", "auth_login_rate_limits",
            "transport_nodes", "transport_fare_cache", "performances", "performance_sync_state",
            "attraction_fees",
            "receipt_image_deletions", "daily_call_counters", "flyway_schema_history", "spring_ai_chat_memory");

    @TestConfiguration
    static class HookedOcr {
        @Bean
        @Primary
        ReceiptOcrClient hookedOcrClient() {
            return new ReceiptOcrClient() {
                @Override
                public String providerName() {
                    return "it";
                }

                @Override
                public OcrResult recognize(byte[] image, String mimeType) {
                    duringOcr.run();
                    return new OcrResult("it-merchant", today(), "KRW", 1000L, List.of(), Map.of());
                }
            };
        }
    }

    @DynamicPropertySource
    static void vapid(DynamicPropertyRegistry registry) {
        registry.add("ssafy.web-push.vapid-public-key", VAPID::publicKey);
        registry.add("ssafy.web-push.vapid-private-key", VAPID::privateKey);
    }

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuthRepository authRepository;

    @Autowired
    private SecretDigests digests;

    @Autowired
    private ReceiptImageStorage storage;

    @Autowired
    private ReceiptRetentionService retentionService;

    @Autowired
    private DailyReportService dailyReportService;

    @Autowired
    private WebPushDispatcher dispatcher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private String loginId;
    private String otherLoginId;

    @BeforeEach
    void prepare() {
        PUSH_SERVICE.reset();
        duringOcr = () -> { };
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id IN (?, ?)",
                passwordEncoder.encode(PASSWORD), userId, otherUserId);
        loginId = loginIdOf(userId);
        otherLoginId = loginIdOf(otherUserId);
    }

    @AfterEach
    void deleteBuckets() {
        executor.shutdownNow();
        for (byte[] key : List.of(loginBucket(loginId), loginBucket(otherLoginId),
                digests.rateLimitScopeHash("address", "127.0.0.1"))) {
            jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?", (Object) key);
        }
    }

    @AfterAll
    static void stopServer() {
        PUSH_SERVICE.close();
    }

    /** 표를 새로 만들고 탈퇴 처리를 빠뜨리면 여기서 실패한다. */
    @Test
    void everyTableIsClassified() {
        Set<String> actual = jdbcTemplate.queryForList(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
                        String.class)
                .stream().map(String::toLowerCase).collect(Collectors.toCollection(TreeSet::new));
        actual.removeAll(PERSONAL_TABLES.keySet());
        actual.removeAll(OTHER_TABLES);
        assertEquals(Set.of(), actual, "탈퇴 때 지울지 정하지 않은 표");
    }

    /** 멤버가 탈퇴하면 남의 여행에 기록한 지출은 남고 "탈퇴한 사용자"가 되며, 올린 영수증과 개인 행은 지워진다(결정 D48). */
    @Test
    void memberWithdrawalKeepsSharedExpensesAndRemovesPersonalRows() throws Exception {
        long sharedTrip = insertTrip(otherUserId, today(), today());
        insertMember(sharedTrip, userId);
        String expenseBody = "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1000,\"spentOn\":\"" + today() + "\"}";
        String location = mockMvc.perform(post("/api/v1/trips/" + sharedTrip + "/expenses")
                        .header(HttpHeaders.AUTHORIZATION, bearer).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(expenseBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        long expenseId = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
        String confirmedKey = insertReceipt(userId, sharedTrip, expenseId, null);
        String pendingKey = insertReceipt(userId, sharedTrip, null, null);
        String ownersKey = insertReceipt(otherUserId, sharedTrip, null, null);
        // 같은 중복 방지 키의 알림이 두 사람에게 하나씩 있을 수 있다(V21).
        insertNotification(userId, sharedTrip, null);
        insertNotification(otherUserId, sharedTrip, null);
        jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)"
                + " VALUES (?, ?, 'it', NOW(3), NOW(3))", userId, sharedTrip);
        jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)"
                + " VALUES (?, ?, 'it', NOW(3), NOW(3))", otherUserId, sharedTrip);

        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());

        // 지출은 남고 기록한 사람은 "탈퇴한 사용자"(기록함, 사람 없음)가 된다.
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expenses WHERE id = ? AND deleted_at IS NULL"
                        + " AND recorded_by_tracked = TRUE AND recorded_by_user_id IS NULL", Integer.class, expenseId));
        assertEquals(List.of(otherUserId), jdbcTemplate.queryForList(
                "SELECT user_id FROM receipts WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(List.of(otherUserId), jdbcTemplate.queryForList(
                "SELECT user_id FROM notifications WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(List.of(otherUserId), jdbcTemplate.queryForList(
                "SELECT user_id FROM chat_conversations WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_members WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trips WHERE id = ? AND deleted_at IS NULL", Long.class, sharedTrip));
        retentionService.purgeQueuedImages();
        assertTrue(storage.read(confirmedKey).isEmpty());
        assertTrue(storage.read(pendingKey).isEmpty());
        assertTrue(storage.read(ownersKey).isPresent());
        storage.delete(ownersKey);
    }

    /**
     * 만든 사람이 탈퇴하면 멤버가 있는 여행은 가장 먼저 참여한 멤버에게 넘어간다(결정 D48). 지출, 장소, 예산, 리포트는 남고
     * 탈퇴한 사람의 개인 자료(영수증, 알림, 대화)와 대기 중 초대만 정리된다. 넘겨받은 사람은 알림을 받는다.
     */
    @Test
    void ownerWithdrawalHandsSharedTripToEarliestMember() throws Exception {
        long sharedTrip = insertTrip(userId, today(), today());
        long later = insertUser();
        jdbcTemplate.update("INSERT INTO trip_members (trip_id, user_id, role, joined_at) VALUES (?, ?, 'EDITOR', ?)",
                sharedTrip, later, Timestamp.from(Instant.now().plusSeconds(60)));
        insertMember(sharedTrip, otherUserId);
        long place = insertPlace(sharedTrip, "kept-" + UUID.randomUUID(), 1_000L);
        long mine = insertExpense(sharedTrip, place, "food", 1000, today());
        long theirs = insertExpense(sharedTrip, null, "food", 2000, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                userId, mine);
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                otherUserId, theirs);
        jdbcTemplate.update("INSERT INTO trip_common_budgets (trip_id, cost_type, planned_cost, updated_at)"
                + " VALUES (?, 'lodging', 5000, NOW(3))", sharedTrip);
        assertTrue(dailyReportService.generateFor(sharedTrip, today()));
        String ownersKey = insertReceipt(userId, sharedTrip, mine, null);
        String membersKey = insertReceipt(otherUserId, sharedTrip, null, null);
        jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)"
                + " VALUES (?, ?, 'it', NOW(3), NOW(3)), (?, ?, 'it', NOW(3), NOW(3))",
                userId, sharedTrip, otherUserId, sharedTrip);
        insertInvitation(sharedTrip, userId, insertUser());
        long versionBefore = tripVersion(sharedTrip);

        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());

        assertEquals(otherUserId, jdbcTemplate.queryForObject(
                "SELECT user_id FROM trips WHERE id = ? AND deleted_at IS NULL", Long.class, sharedTrip));
        assertTrue(tripVersion(sharedTrip) > versionBefore);
        assertEquals(List.of(later), jdbcTemplate.queryForList(
                "SELECT user_id FROM trip_members WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(1L, count("trip_places", sharedTrip));
        assertEquals(1L, count("trip_common_budgets", sharedTrip));
        assertEquals(1L, count("reports", sharedTrip));
        assertEquals(2L, count("expenses", sharedTrip));
        assertEquals(Map.of("recorded_by_user_id", Optional.empty(), "recorded_by_tracked", true),
                recorder(mine), "the withdrawn recorder shows as WITHDRAWN");
        assertEquals(List.of(membersKey), jdbcTemplate.queryForList(
                "SELECT storage_key FROM receipts WHERE trip_id = ?", String.class, sharedTrip));
        assertEquals(List.of(otherUserId), jdbcTemplate.queryForList(
                "SELECT user_id FROM chat_conversations WHERE trip_id = ?", Long.class, sharedTrip));
        assertEquals(List.of("CANCELLED"), jdbcTemplate.queryForList(
                "SELECT status FROM trip_invitations WHERE trip_id = ?", String.class, sharedTrip));
        assertEquals(List.of("DAILY_REPORT", "TRIP_OWNERSHIP_TRANSFERRED"), jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE trip_id = ? AND user_id = ? ORDER BY CAST(type AS CHAR)",
                String.class, sharedTrip, otherUserId));
        assertEquals(List.of("DAILY_REPORT"), jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE trip_id = ? AND user_id = ?", String.class, sharedTrip, later));

        mockMvc.perform(get("/api/v1/trips/" + sharedTrip).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myRole").value("OWNER"))
                .andExpect(jsonPath("$.memberCount").value(2));
        mockMvc.perform(get("/api/v1/trips/" + sharedTrip + "/expenses/" + mine)
                        .header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.recordedBy.state").value("WITHDRAWN"))
                .andExpect(jsonPath("$.receiptId").isEmpty());
        retentionService.purgeQueuedImages();
        assertTrue(storage.read(ownersKey).isEmpty());
        assertTrue(storage.read(membersKey).isPresent());
        storage.delete(membersKey);
    }

    private long count(String table, long tripId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE trip_id = ?", Long.class, tripId);
    }

    private Map<String, Object> recorder(long expenseId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT recorded_by_user_id, recorded_by_tracked FROM expenses WHERE id = ?", expenseId);
        return Map.of("recorded_by_user_id", Optional.ofNullable(row.get("recorded_by_user_id")),
                "recorded_by_tracked", row.get("recorded_by_tracked"));
    }

    /** 삭제한 여행은 넘기지 않는다. 그 여행의 멤버 행(영수증, 알림, 대화, 멤버, 초대)까지 FK 오류 없이 지워진다. */
    @Test
    void ownerWithdrawalRemovesMembersRowsOfOwnDeletedTrips() throws Exception {
        long ownTrip = insertTrip(userId, today(), today());
        insertMember(ownTrip, otherUserId);
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", ownTrip);
        long expenseId = insertExpense(ownTrip, null, "food", 1000, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                otherUserId, expenseId);
        String membersKey = insertReceipt(otherUserId, ownTrip, expenseId, null);
        insertNotification(otherUserId, ownTrip, null);
        jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)"
                + " VALUES (?, ?, 'it', NOW(3), NOW(3))", otherUserId, ownTrip);
        jdbcTemplate.update("INSERT INTO chat_turns (user_id, conversation_id, key_digest, request_fingerprint, state,"
                + " question, created_at) SELECT user_id, id, UNHEX(SHA2(CONCAT('it-member', id), 256)), ?, 'SUCCEEDED',"
                + " 'q', NOW(3) FROM chat_conversations WHERE trip_id = ?", new byte[32], ownTrip);
        long stranger = insertUser();
        insertInvitation(ownTrip, userId, stranger);

        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());

        assertNoTripRows(List.of(ownTrip));
        for (String table : List.of("trip_members", "trip_invitations", "chat_conversations")) {
            assertEquals(0L, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE trip_id = ?", Long.class, ownTrip), table);
        }
        // 멤버의 질문 기록은 같은 키 재전송을 위해 내용 없이 남는다.
        assertEquals(List.of("TRIP_DELETED"), jdbcTemplate.queryForList(
                "SELECT error_code FROM chat_turns WHERE user_id = ? AND question IS NULL", String.class, otherUserId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE id = ?", Long.class, otherUserId));
        retentionService.purgeQueuedImages();
        assertTrue(storage.read(membersKey).isEmpty());
    }

    @Test
    void deletesEveryRowOfTheUserOnlyAndQueuesImages() throws Exception {
        Filled mine = fillEveryTable(userId);
        Filled others = fillEveryTable(otherUserId);
        PERSONAL_TABLES.keySet().forEach(table -> assertTrue(rows(table, userId) > 0, table + "에 데이터가 없다"));
        Map<String, Long> othersBefore = rowsOf(otherUserId);
        Map<String, Long> sharedBefore = sharedRows();
        List<String> lookupScopes = List.of("transport-lookup:user", "transport-call:user", "attraction-fee-call:user");
        for (String scope : lookupScopes) {
            jdbcTemplate.update("INSERT INTO auth_login_rate_limits (scope_hash, attempts, window_started_at, updated_at)"
                    + " VALUES (?, 1, NOW(3), NOW(3))", (Object) digests.rateLimitScopeHash(scope, Long.toString(userId)));
        }
        Session phone = login(loginId);
        Session pc = login(loginId);
        wrongLogin(otherLoginId);
        mockMvc.perform(get("/api/v1/idempotency-operations/" + UUID.randomUUID())
                        .param("operationScope", "trip.create:user:" + userId)
                        .header(HttpHeaders.AUTHORIZATION, phone.bearer()))
                .andExpect(status().isNotFound());

        withdraw(phone.bearer(), PASSWORD)
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refreshToken=;")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/v1/auth")));

        assertNothingLeft(mine.tripIds());
        assertEquals(othersBefore, rowsOf(otherUserId));
        assertEquals(sharedBefore, sharedRows());
        assertEquals(0, buckets(loginBucket(loginId)));
        assertEquals(0, buckets(digests.rateLimitScopeHash("idempotency-lookup:user", Long.toString(userId))));
        for (String scope : lookupScopes) {
            assertEquals(0, buckets(digests.rateLimitScopeHash(scope, Long.toString(userId))));
        }
        assertEquals(1, buckets(loginBucket(otherLoginId)));

        // 모든 기기의 access token과 refresh token이 바로 거절된다.
        for (String token : List.of(phone.bearer(), pc.bearer(), bearer)) {
            mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(pc.cookie())
                        .header(HttpHeaders.ORIGIN, "https://app.example.com").header("X-Refresh-Request", "1"))
                .andExpect(status().isUnauthorized());
        withdraw(phone.bearer(), PASSWORD).andExpect(status().isUnauthorized());
        mockMvc.perform(loginRequest(loginId, PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // 정기 작업이 탈퇴한 사용자의 데이터를 다시 만들지 않는다.
        assertFalse(dailyReportService.generateFor(mine.tripIds().get(0), today()));

        // 이미지는 커밋 뒤 대기열로 지운다. 다른 사용자의 이미지는 남는다.
        retentionService.purgeQueuedImages();
        for (String key : mine.imageKeys()) {
            assertTrue(storage.read(key).isEmpty());
            assertEquals(0, queued(key));
        }
        for (String key : others.imageKeys()) {
            assertTrue(storage.read(key).isPresent());
        }
        withdraw(otherBearer, PASSWORD).andExpect(status().isNoContent());
        retentionService.purgeQueuedImages();
    }

    @Test
    void failureInTheMiddleRollsEverythingBack() throws Exception {
        Filled mine = fillEveryTable(userId);
        Map<String, Long> before = rowsOf(userId);
        // 마지막 문장(users 삭제)만 실패하게 한다.
        jdbcTemplate.execute(
                "CREATE TABLE it_withdrawal_block (user_id BIGINT, FOREIGN KEY (user_id) REFERENCES users(id))");
        try {
            jdbcTemplate.update("INSERT INTO it_withdrawal_block VALUES (?)", userId);
            withdraw(bearer, PASSWORD)
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        } finally {
            jdbcTemplate.execute("DROP TABLE it_withdrawal_block");
        }

        assertEquals(before, rowsOf(userId));
        for (String key : mine.imageKeys()) {
            assertEquals(0, queued(key));
            assertTrue(storage.read(key).isPresent());
        }
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());

        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());
        assertNothingLeft(mine.tripIds());
        retentionService.purgeQueuedImages();
    }

    @Test
    void passwordIsCheckedWithTheLoginLimit() throws Exception {
        mockMvc.perform(withdrawalRequest(null, PASSWORD)).andExpect(status().isUnauthorized());
        for (String body : List.of("{}", "{\"currentPassword\":\" \"}",
                "{\"currentPassword\":\"" + "a".repeat(257) + "\"}")) {
            mockMvc.perform(post(WITHDRAWAL).header(HttpHeaders.AUTHORIZATION, bearer)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.errors[0].field").value("currentPassword"));
        }
        // 로그인 실패 1회와 합쳐 3회가 한도다. 72바이트를 넘는 비밀번호도 틀린 것으로 센다.
        wrongLogin(loginId);
        for (String wrong : List.of("wrong-password", PASSWORD + "a".repeat(72))) {
            withdraw(bearer, wrong)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"));
        }
        withdraw(bearer, PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        mockMvc.perform(loginRequest(loginId, PASSWORD)).andExpect(status().isTooManyRequests());

        assertEquals(1, rows("users", userId));
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());
        withdraw(otherBearer, PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    void sameLoginIdCanRegisterAgainWithoutOldData() throws Exception {
        String key = UUID.randomUUID().toString();
        mockMvc.perform(createTrip(bearer, key)).andExpect(status().isCreated());
        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());

        String created = mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId
                                + "\",\"password\":\"another-password\",\"nickname\":\"again\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long oldUserId = userId;
        userId = Long.parseLong(JsonPath.read(created, "$.id"));
        assertTrue(userId > oldUserId);
        mockMvc.perform(loginRequest(loginId, PASSWORD)).andExpect(status().isUnauthorized());
        String again = session(mockMvc.perform(loginRequest(loginId, "another-password"))).bearer();

        mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, again))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, again))
                .andExpect(jsonPath("$.items").isEmpty());
        // 옛 멱등 키를 다시 써도 옛 응답이 아니라 새 요청으로 처리한다.
        mockMvc.perform(createTrip(again, key))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotency-Replayed"));
        // 옛 토큰은 같은 아이디로 다시 가입해도 살아나지 않는다.
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void twoWithdrawalsAtOnceDeleteOnce() throws Exception {
        Callable<Integer> call = () -> statusOf(withdrawalRequest(bearer, PASSWORD));
        Set<Integer> statuses = new TreeSet<>();
        for (Future<Integer> result : executor.invokeAll(List.of(call, call))) {
            statuses.add(result.get(30, TimeUnit.SECONDS));
        }
        assertEquals(Set.of(204, 401), statuses);
        assertEquals(0, rows("users", userId));
        assertEquals(0, buckets(loginBucket(loginId)));
    }

    /** 먼저 시작한 저장은 끝날 때까지 기다렸다가 함께 지운다. */
    @Test
    void withdrawalWaitsForWritesInProgress() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> writer = executor.submit(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                    jdbcTemplate.queryForList("SELECT id FROM trips WHERE id = ? FOR UPDATE", tripId);
                    insertExpense(tripId, null, "food", 1000, today());
                    written.countDown();
                    await(release);
                }));
        assertTrue(written.await(10, TimeUnit.SECONDS));
        Future<Integer> withdrawal = executor.submit(() -> statusOf(withdrawalRequest(bearer, PASSWORD)));
        assertStillRunning(withdrawal);
        release.countDown();
        writer.get(10, TimeUnit.SECONDS);
        assertEquals(204, withdrawal.get(30, TimeUnit.SECONDS));
        assertNothingLeft(List.of(tripId));
    }

    /** 여행을 잠근 채 알림을 넣는 작업(예산 판정, 23:00 배치)과 교착해도 탈퇴는 끝난다. */
    @Test
    void withdrawalSurvivesDeadlockWithNotificationWriters() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        CountDownLatch locked = new CountDownLatch(1);
        Future<?> writer = executor.submit(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                    jdbcTemplate.queryForList("SELECT id FROM trips WHERE id = ? FOR UPDATE", tripId);
                    // 바뀐 행이 많은 쪽이 살아남으므로 탈퇴가 희생되게 한다.
                    for (int i = 0; i < 50; i++) {
                        insertExpense(tripId, null, "food", 1000, today());
                    }
                    locked.countDown();
                    sleep(1500);
                    insertNotification(userId, tripId, null);
                }));
        assertTrue(locked.await(20, TimeUnit.SECONDS));
        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());
        writer.get(10, TimeUnit.SECONDS);
        assertNothingLeft(List.of(tripId));
    }

    /** 인증을 통과한 뒤 탈퇴가 먼저 커밋되면 저장하지 않고 401이다. */
    @Test
    void writesThatLoseTheRaceAreRejected() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> withdrawal = executor.submit(() ->
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                    jdbcTemplate.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", userId);
                    locked.countDown();
                    await(release);
                    jdbcTemplate.update("DELETE FROM refresh_sessions WHERE user_id = ?", userId);
                    jdbcTemplate.update("DELETE FROM trips WHERE user_id = ?", userId);
                    jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
                }));
        assertTrue(locked.await(10, TimeUnit.SECONDS));
        // 커넥션 풀이 5개라 잠금을 기다리는 요청은 네 개까지만 둔다.
        List<Future<MockHttpServletResponse>> writes = new ArrayList<>();
        for (RequestBuilder request : List.of(
                createTrip(bearer, UUID.randomUUID().toString()),
                upload(bearer, tripId, 1),
                subscribe(bearer, PUSH_SERVICE.newSubscription()),
                preferences(bearer))) {
            writes.add(executor.submit(() -> mockMvc.perform(request).andReturn().getResponse()));
        }
        for (Future<MockHttpServletResponse> write : writes) {
            assertStillRunning(write);
        }
        release.countDown();
        withdrawal.get(10, TimeUnit.SECONDS);
        for (Future<MockHttpServletResponse> write : writes) {
            MockHttpServletResponse response = write.get(30, TimeUnit.SECONDS);
            assertEquals(401, response.getStatus(), response.getContentAsString());
            assertEquals("UNAUTHORIZED", JsonPath.read(response.getContentAsString(), "$.code"));
        }
        assertNothingLeft(List.of(tripId));
    }

    /** 실제 API를 섞어 부르며 탈퇴한다. 순서와 관계없이 행과 이미지가 남거나 푸시가 나가면 안 된다. */
    @Test
    void nothingSurvivesConcurrentRequests() throws Exception {
        for (int round = 0; round < 5; round++) {
            long id = insertUser();
            jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", passwordEncoder.encode(PASSWORD), id);
            String token = login(loginIdOf(id)).bearer();
            // 저장하면 예산 알림과 푸시까지 이어지게 예산을 작게 둔다.
            long tripId = insertTrip(id, today(), today(), 100L);
            mockMvc.perform(subscribe(token, PUSH_SERVICE.newSubscription())).andExpect(status().isCreated());
            mockMvc.perform(preferences(token)).andExpect(status().isOk());
            Set<String> keys = ConcurrentHashMap.newKeySet();
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int seed = i;
                calls.add(() -> statusOf(createExpense(token, tripId)));
                calls.add(() -> statusOf(upload(token, tripId, seed)));
                calls.add(() -> {
                    keys.addAll(jdbcTemplate.queryForList(
                            "SELECT storage_key FROM receipts WHERE user_id = ?", String.class, id));
                    return 200;
                });
            }
            calls.add(5, () -> dailyReportService.generateFor(tripId, today()) ? 200 : 404);
            calls.add(6, () -> statusOf(withdrawalRequest(token, PASSWORD)));
            assertEquals(204, executor.invokeAll(calls).get(6).get());
            int sent = PUSH_SERVICE.requests().size();
            awaitBudgetAlerts();

            for (String table : PERSONAL_TABLES.keySet()) {
                assertEquals(0, rows(table, id), table);
            }
            assertNoTripRows(List.of(tripId));
            retentionService.purgeQueuedImages();
            for (String key : keys) {
                assertTrue(storage.read(key).isEmpty());
            }
            dispatcher.processDue();
            Thread.sleep(200);
            assertEquals(sent, PUSH_SERVICE.requests().size());
            jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?",
                    (Object) digests.rateLimitScopeHash("address", "127.0.0.1"));
        }
    }

    @Test
    void ocrResultIsDroppedWhenUserWithdrawsDuringRecognition() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        CountDownLatch recognizing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        duringOcr = () -> {
            recognizing.countDown();
            await(release);
        };
        mockMvc.perform(upload(bearer, tripId, 3)).andExpect(status().isAccepted());
        assertTrue(recognizing.await(10, TimeUnit.SECONDS));
        String key = jdbcTemplate.queryForObject(
                "SELECT storage_key FROM receipts WHERE user_id = ?", String.class, userId);

        withdraw(bearer, PASSWORD).andExpect(status().isNoContent());
        release.countDown();
        Thread.sleep(300);

        assertNothingLeft(List.of(tripId));
        retentionService.purgeQueuedImages();
        assertTrue(storage.read(key).isEmpty());
    }

    /** 발송 중인 푸시가 끝난 뒤에 응답하고, 같은 알림의 나머지 기기에는 보내지 않는다. */
    @Test
    void noPushLeavesTheServerAfterTheResponse() throws Exception {
        mockMvc.perform(subscribe(bearer, PUSH_SERVICE.newSubscription())).andExpect(status().isCreated());
        mockMvc.perform(subscribe(bearer, PUSH_SERVICE.newSubscription())).andExpect(status().isCreated());
        mockMvc.perform(preferences(bearer)).andExpect(status().isOk());
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PUSH_SERVICE.respondWith(request -> {
            sending.countDown();
            await(release);
            return WebPushMockServer.Response.of(503);
        });
        long tripId = insertTrip(userId, today(), today(), null);
        assertTrue(dailyReportService.generateFor(tripId, today()));
        assertTrue(sending.await(10, TimeUnit.SECONDS));

        Future<Integer> withdrawal = executor.submit(() -> statusOf(withdrawalRequest(bearer, PASSWORD)));
        assertStillRunning(withdrawal);
        assertEquals(0, rows("users", userId));
        release.countDown();
        assertEquals(204, withdrawal.get(30, TimeUnit.SECONDS));

        Thread.sleep(300);
        dispatcher.processDue();
        assertEquals(1, PUSH_SERVICE.requests().size());
        assertNothingLeft(List.of(tripId));
    }

    private record Session(String bearer, Cookie cookie) {
    }

    /** 영수증 이미지 키는 저장소에 파일이 남아 있는 것만. */
    private record Filled(List<Long> tripIds, List<String> imageKeys) {
    }

    /** 사용자와 연결된 모든 표에 행을 넣는다. 삭제된 여행·소비·장소와 여러 번 회전한 세션을 포함한다. */
    private Filled fillEveryTable(long id) {
        List<Long> trips = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        Timestamp now = Timestamp.from(Instant.now());
        for (boolean deleted : new boolean[] {false, true}) {
            long tripId = insertTrip(id, today(), today());
            trips.add(tripId);
            long placeId = insertPlace(tripId, "it-place", 1000L);
            long expenseId = insertExpense(tripId, placeId, "food", 1000, today());
            long deletedExpenseId = insertExpense(tripId, null, "etc", 1000, today());
            jdbcTemplate.update("UPDATE expenses SET deleted_at = ? WHERE id = ?", now, deletedExpenseId);
            jdbcTemplate.update("UPDATE trip_places SET removed_at = ? WHERE id = ?", now, placeId);
            jdbcTemplate.update(
                    "INSERT INTO trip_common_budgets (trip_id, cost_type, planned_cost, updated_at) VALUES (?, 'etc', 1, ?)",
                    tripId, now);
            keys.add(insertReceipt(id, tripId, expenseId, null));
            keys.add(insertReceipt(id, tripId, null, null));
            storage.delete(insertReceipt(id, tripId, null, now));
            jdbcTemplate.update(
                    """
                    INSERT INTO reports (trip_id, kind, report_date, source_version, numeric_snapshot, generated_at)
                    VALUES (?, 'daily', ?, 0, '{}', ?)
                    """,
                    tripId, java.sql.Date.valueOf(today()), now);
            long reportId = jdbcTemplate.queryForObject("SELECT id FROM reports WHERE trip_id = ?", Long.class, tripId);
            jdbcTemplate.update(
                    "INSERT INTO ai_summaries (report_id, summary, created_at, updated_at) VALUES (?, 'it', ?, ?)",
                    reportId, now, now);
            insertNotification(id, tripId, reportId);
            jdbcTemplate.update(
                    """
                    INSERT INTO push_subscriptions
                        (user_id, endpoint_hash, endpoint_enc, p256dh_enc, auth_enc, created_at, updated_at)
                    VALUES (?, ?, 'x', 'x', 'x', ?, ?)
                    """,
                    id, digests.refreshTokenHash("push:" + tripId), now, now);
            jdbcTemplate.update(
                    """
                    INSERT INTO notification_deliveries
                        (notification_id, push_subscription_id, status, created_at, updated_at)
                    SELECT n.id, s.id, 'SENT', ?, ? FROM notifications n
                    JOIN push_subscriptions s ON s.user_id = n.user_id WHERE n.trip_id = ?
                    """,
                    now, now, tripId);
            jdbcTemplate.update(
                    """
                    INSERT INTO idempotency_operations
                        (user_id, operation_scope, key_digest, request_fingerprint, state, created_at)
                    VALUES (?, ?, ?, ?, 'IN_PROGRESS', ?)
                    """,
                    id, "it:trip:" + tripId, new byte[32], new byte[32], now);
            jdbcTemplate.update(
                    """
                    INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)
                    VALUES (?, ?, 'it', ?, ?)
                    """,
                    id, tripId, now, now);
            // 대화에 속한 질문과, 대화 없이 처리 중인 질문
            jdbcTemplate.update(
                    """
                    INSERT INTO chat_turns
                        (user_id, conversation_id, key_digest, request_fingerprint, state, question, created_at)
                    SELECT user_id, id, UNHEX(SHA2(CONCAT('it', id), 256)), ?, 'SUCCEEDED', 'it', ?
                    FROM chat_conversations WHERE trip_id = ?
                    """,
                    new byte[32], now, tripId);
            // V15가 남긴 합치기 전 기록
            jdbcTemplate.update(
                    """
                    INSERT INTO chat_merge_conversations
                        (conversation_id, user_id, trip_id, title, created_at, last_message_at, merged_into_id)
                    SELECT id, user_id, trip_id, title, created_at, last_message_at, id
                    FROM chat_conversations WHERE trip_id = ?
                    """,
                    tripId);
            jdbcTemplate.update(
                    """
                    INSERT INTO chat_merge_turns (turn_id, conversation_id)
                    SELECT t.id, t.conversation_id
                    FROM chat_turns t JOIN chat_conversations c ON c.id = t.conversation_id WHERE c.trip_id = ?
                    """,
                    tripId);
            jdbcTemplate.update(
                    """
                    INSERT INTO chat_turns (user_id, key_digest, request_fingerprint, state, created_at)
                    VALUES (?, UNHEX(SHA2(?, 256)), ?, 'IN_PROGRESS', ?)
                    """,
                    id, "it-running" + tripId, new byte[32], now);
            if (deleted) {
                jdbcTemplate.update("UPDATE trips SET deleted_at = ? WHERE id = ?", now, tripId);
            }
        }
        // 함께 쓰는 여행(결정 D48): 내 여행의 멤버와 초대, 남의 여행에서 나의 멤버 자격과 받은 초대.
        // 살아 있는 여행에 멤버가 있으면 탈퇴 때 넘어가므로(ownerWithdrawalHandsSharedTripToEarliestMember) 삭제한 여행에 둔다.
        long friend = insertUser();
        long friendTrip = insertTrip(friend, today(), today());
        insertMember(trips.get(1), friend);
        insertMember(friendTrip, id);
        insertInvitation(trips.get(1), id, friend);
        insertInvitation(friendTrip, friend, id);
        jdbcTemplate.update("INSERT INTO notification_preferences (user_id, updated_at) VALUES (?, ?)", id, now);
        jdbcTemplate.update(
                "INSERT INTO chat_daily_usage (user_id, usage_date, request_count) VALUES (?, ?, 1)",
                id, java.sql.Date.valueOf(today()));
        // 앞 세션이 뒤 세션을 가리키는 회전 이력과, 방향이 거꾸로인 참조
        UUID family = UUID.randomUUID();
        Instant issued = Instant.now();
        long[] sessions = new long[3];
        for (int i = 0; i < sessions.length; i++) {
            sessions[i] = authRepository.createRefreshSession(
                    id, digests.refreshTokenHash(family + ":" + i), family, issued, issued.plusSeconds(60));
        }
        authRepository.revokeRefreshSession(sessions[0], issued, sessions[1]);
        authRepository.revokeRefreshSession(sessions[2], issued, sessions[1]);
        return new Filled(trips, keys);
    }

    private void insertInvitation(long tripId, long inviterId, long inviteeId) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, invitee_user_id, pending_invitee_user_id,
                                              status, expires_at, created_at)
                VALUES (?, ?, 'USER', ?, ?, 'PENDING', ?, ?)
                """,
                tripId, inviterId, inviteeId, inviteeId, Timestamp.from(Instant.now().plusSeconds(3600)), now);
    }

    private void insertNotification(long ownerId, long tripId, Long reportId) {
        jdbcTemplate.update(
                """
                INSERT INTO notifications (user_id, trip_id, report_id, type, dedupe_key, title, body, payload, created_at)
                VALUES (?, ?, ?, 'DAILY_REPORT', ?, 'it', 'it', '{}', ?)
                """,
                ownerId, tripId, reportId, "it:" + tripId, Timestamp.from(Instant.now()));
    }

    private String insertReceipt(long ownerId, long tripId, Long expenseId, Timestamp imageDeletedAt) {
        String key = "receipts/" + UUID.randomUUID() + ".png";
        storage.store(key, new byte[] {1});
        jdbcTemplate.update(
                """
                INSERT INTO receipts
                    (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status, merchant_name,
                     ocr_payload, expense_id, uploaded_at, image_deleted_at)
                VALUES (?, ?, ?, 'image/png', 1, ?, ?, 'it', '{}', ?, ?, ?)
                """,
                ownerId, tripId, key, new byte[32], expenseId == null ? "REVIEW_REQUIRED" : "CONFIRMED", expenseId,
                Timestamp.from(Instant.now()), imageDeletedAt);
        return key;
    }

    private void assertNothingLeft(List<Long> tripIds) {
        for (String table : PERSONAL_TABLES.keySet()) {
            assertEquals(0, rows(table, userId), table);
        }
        assertNoTripRows(tripIds);
    }

    /** trips가 없으면 위 조건으로는 남은 하위 행을 볼 수 없으므로 여행 ID로도 확인한다. */
    private void assertNoTripRows(List<Long> tripIds) {
        for (long tripId : tripIds) {
            for (String table : List.of("trip_places", "trip_common_budgets", "expenses", "reports", "receipts",
                    "notifications")) {
                assertEquals(0L, jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM " + table + " WHERE trip_id = ?", Long.class, tripId), table);
            }
        }
    }

    private Map<String, Long> rowsOf(long id) {
        Map<String, Long> counts = new TreeMap<>();
        PERSONAL_TABLES.keySet().forEach(table -> counts.put(table, rows(table, id)));
        return counts;
    }

    private Map<String, Long> sharedRows() {
        Map<String, Long> counts = new TreeMap<>();
        for (String table : List.of("regions", "place_types", "attractions", "attraction_sync_state")) {
            counts.put(table, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        return counts;
    }

    private long rows(String table, long id) {
        String condition = PERSONAL_TABLES.get(table);
        Object[] arguments = new Object[(int) condition.chars().filter(c -> c == '?').count()];
        java.util.Arrays.fill(arguments, id);
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + condition, Long.class, arguments);
    }

    private int queued(String key) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM receipt_image_deletions WHERE storage_key = ?", Integer.class, key);
    }

    private int buckets(byte[] key) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM auth_login_rate_limits WHERE scope_hash = ?", Integer.class, (Object) key);
    }

    private byte[] loginBucket(String id) {
        return digests.rateLimitScopeHash("login", authRepository.loginIdCollationKey(id));
    }

    private String loginIdOf(long id) {
        return jdbcTemplate.queryForObject("SELECT login_id FROM users WHERE id = ?", String.class, id);
    }

    private Session login(String id) throws Exception {
        return session(mockMvc.perform(loginRequest(id, PASSWORD)));
    }

    private void wrongLogin(String id) throws Exception {
        mockMvc.perform(loginRequest(id, "wrong-password")).andExpect(status().isUnauthorized());
    }

    private static Session session(ResultActions result) throws Exception {
        MockHttpServletResponse response = result.andExpect(status().isOk()).andReturn().getResponse();
        return new Session("Bearer " + JsonPath.read(response.getContentAsString(), "$.accessToken"),
                response.getCookie("refreshToken"));
    }

    private static RequestBuilder loginRequest(String id, String password) {
        return post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + id + "\",\"password\":\"" + password + "\"}");
    }

    private ResultActions withdraw(String token, String password) throws Exception {
        return mockMvc.perform(withdrawalRequest(token, password));
    }

    private static RequestBuilder withdrawalRequest(String token, String password) {
        MockHttpServletRequestBuilder request = post(WITHDRAWAL).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + password + "\"}");
        return token == null ? request : request.header(HttpHeaders.AUTHORIZATION, token);
    }

    private static RequestBuilder createTrip(String token, String key) {
        return post("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"it\",\"startDate\":\"" + today() + "\",\"endDate\":\"" + today() + "\"}");
    }

    private static RequestBuilder createExpense(String token, long tripId) {
        return post("/api/v1/trips/" + tripId + "/expenses").header(HttpHeaders.AUTHORIZATION, token)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":60000,\"spentOn\":\"" + today() + "\"}");
    }

    private static RequestBuilder upload(String token, long tripId, int seed) throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, seed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return multipart("/api/v1/trips/" + tripId + "/receipts")
                .file(new MockMultipartFile("file", "r.png", "image/png", out.toByteArray()))
                .header(HttpHeaders.AUTHORIZATION, token)
                .header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private static RequestBuilder subscribe(String token, WebPushMockServer.Subscription browser) {
        return put("/api/v1/users/me/push-subscriptions").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"" + browser.endpoint() + "\",\"keys\":{\"p256dh\":\"" + browser.p256dh()
                        + "\",\"auth\":\"" + browser.auth() + "\"}}");
    }

    private static RequestBuilder preferences(String token) {
        return put("/api/v1/users/me/notification-preferences").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"dailyReportInAppEnabled\":true,\"budget80Enabled\":true,\"budgetExceededEnabled\":true,"
                        + "\"dailyTargetExceededEnabled\":true,\"webPushEnabled\":true}");
    }

    private int statusOf(RequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }

    private static void assertStillRunning(Future<?> future) throws Exception {
        try {
            future.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException expected) {
            return;
        }
        throw new AssertionError("Finished without waiting.");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Latch was not released in time.");
            }
        } catch (InterruptedException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
