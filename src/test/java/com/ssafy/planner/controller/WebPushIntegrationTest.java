package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.external.WebPushMockServer;
import com.ssafy.planner.service.DailyReportService;
import com.ssafy.planner.service.WebPushDispatcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * 웹 푸시 구독 API와 발송을 목 푸시 서비스로 검증한다. 실제 브라우저 푸시 서비스는 호출하지 않는다.
 * 재시도 스케줄러는 끄고 {@link WebPushDispatcher#processDue()}를 직접 부른다.
 */
@TestPropertySource(properties = {
    "ssafy.web-push.enabled=true",
    "ssafy.web-push.vapid-subject=mailto:it@example.com",
    "ssafy.web-push.retry-scheduler-enabled=false",
    "ssafy.web-push.allow-insecure-endpoints=true",
    "ssafy.web-push.allowed-endpoint-hosts=fcm.googleapis.com,127.0.0.1"
})
class WebPushIntegrationTest extends ApiIntegrationTestSupport {
    private static final WebPushMockServer PUSH_SERVICE = startServer();
    private static final WebPushMockServer.VapidKeys VAPID = vapidKeys();
    private static final String FCM_ENDPOINT = "https://fcm.googleapis.com/fcm/send/it-";

    @Autowired
    private DailyReportService dailyReportService;

    @Autowired
    private WebPushDispatcher dispatcher;

    @DynamicPropertySource
    static void vapid(DynamicPropertyRegistry registry) {
        registry.add("ssafy.web-push.vapid-public-key", VAPID::publicKey);
        registry.add("ssafy.web-push.vapid-private-key", VAPID::privateKey);
    }

    @AfterAll
    static void stopServer() {
        PUSH_SERVICE.close();
    }

    @BeforeEach
    void resetServer() {
        PUSH_SERVICE.reset();
    }

    @Test
    void vapidPublicKeyRequiresLogin() throws Exception {
        mockMvc.perform(get("/api/v1/push/vapid-public-key").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicKey").value(VAPID.publicKey()));
        mockMvc.perform(get("/api/v1/push/vapid-public-key"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void registerIsIdempotentPerEndpointAndHidesSecrets() throws Exception {
        WebPushMockServer.Subscription browser = PUSH_SERVICE.newSubscription();
        String endpoint = FCM_ENDPOINT + java.util.UUID.randomUUID();
        String body = subscriptionJson(endpoint, browser.p256dh(), browser.auth(), null);

        String created = mockMvc.perform(put("/api/v1/users/me/push-subscriptions")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.createdAt").isString())
                .andExpect(jsonPath("$.expirationTime").isEmpty())
                .andExpect(jsonPath("$.endpoint").doesNotExist())
                .andExpect(jsonPath("$.keys").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");

        long expiration = Instant.now().plus(Duration.ofDays(30)).toEpochMilli();
        mockMvc.perform(put("/api/v1/users/me/push-subscriptions")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(endpoint, browser.p256dh(), browser.auth(), expiration)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.expirationTime").isString());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE user_id = ?", Long.class, userId));

        // endpoint·키 원문은 DB에 그대로 남지 않는다.
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT endpoint_enc, p256dh_enc FROM push_subscriptions WHERE id = ?", Long.parseLong(id));
        assertFalse(new String((byte[]) row.get("endpoint_enc"), StandardCharsets.ISO_8859_1).contains("fcm.googleapis"));

        // 같은 브라우저에서 다른 사용자로 다시 등록하면 그 사용자에게 옮겨진다(구독은 endpoint당 하나).
        mockMvc.perform(put("/api/v1/users/me/push-subscriptions")
                        .header(HttpHeaders.AUTHORIZATION, otherBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
        assertEquals(otherUserId, jdbcTemplate.queryForObject(
                "SELECT user_id FROM push_subscriptions WHERE id = ?", Long.class, Long.parseLong(id)));
    }

    @Test
    void registerValidatesSubscription() throws Exception {
        WebPushMockServer.Subscription browser = PUSH_SERVICE.newSubscription();
        String path = "/api/v1/users/me/push-subscriptions";

        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"" + FCM_ENDPOINT + "x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("keys"))
                .andExpect(jsonPath("$.errors[0].code").value("NOT_NULL"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(FCM_ENDPOINT + "x", browser.p256dh(), "c2hvcnQ", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("keys.auth"))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_KEY"));
        // 65바이트 비압축 형식이지만 곡선 위의 점이 아니다.
        String offCurve = "BAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE";
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(FCM_ENDPOINT + "x", offCurve, browser.auth(), null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("keys.p256dh"))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_KEY"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson("https://push.evil.example/x", browser.p256dh(), browser.auth(), null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("endpoint"))
                .andExpect(jsonPath("$.errors[0].code").value("UNSUPPORTED_PUSH_SERVICE"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson("https://evilfcm.googleapis.com.example/x",
                                browser.p256dh(), browser.auth(), null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("UNSUPPORTED_PUSH_SERVICE"));
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(FCM_ENDPOINT + "x", browser.p256dh(), browser.auth(),
                                Instant.now().minusSeconds(60).toEpochMilli())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("expirationTime"))
                .andExpect(jsonPath("$.errors[0].code").value("EXPIRED"));
        mockMvc.perform(put(path).contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(FCM_ENDPOINT + "x", browser.p256dh(), browser.auth(), null)))
                .andExpect(status().isUnauthorized());
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE user_id = ?", Long.class, userId));
    }

    @Test
    void unregisterOnlyOwnSubscription() throws Exception {
        String id = register(bearer, PUSH_SERVICE.newSubscription());
        String path = "/api/v1/users/me/push-subscriptions/" + id;

        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/users/me/push-subscriptions/abc").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE user_id = ?", Long.class, userId));
    }

    @Test
    void notificationIsPushedAfterCommitAndEncryptedForBrowser() throws Exception {
        WebPushMockServer.Subscription browser = PUSH_SERVICE.newSubscription();
        String subscriptionId = register(bearer, browser);
        enableWebPush(bearer, true);
        long tripId = insertTrip(userId, today(), today(), null);

        dailyReportService.generateFor(tripId, today());

        long notificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM notifications WHERE trip_id = ? AND type = 'DAILY_REPORT'", Long.class, tripId);
        await(() -> "SENT".equals(deliveryStatus(notificationId)));
        Map<String, Object> delivery = delivery(notificationId);
        assertEquals(1, ((Number) delivery.get("attempt_count")).intValue());
        assertEquals(201, ((Number) delivery.get("last_status_code")).intValue());
        assertNotNull(delivery.get("provider_message_id"));
        assertNotNull(delivery.get("sent_at"));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM push_subscriptions WHERE id = ?", Timestamp.class,
                Long.parseLong(subscriptionId)));

        List<WebPushMockServer.Request> requests = PUSH_SERVICE.requests();
        assertEquals(1, requests.size());
        WebPushMockServer.Request request = requests.get(0);
        assertEquals("aes128gcm", request.header("Content-Encoding"));
        assertTrue(Long.parseLong(request.header("TTL")) > 0);
        assertTrue(PUSH_SERVICE.verifyVapid(request, VAPID.publicKey()).contains("\"sub\":\"mailto:it@example.com\""));
        String message = PUSH_SERVICE.decrypt(request);
        assertEquals(Long.toString(notificationId), JsonPath.read(message, "$.notificationId"));
        assertEquals("DAILY_REPORT", JsonPath.read(message, "$.type"));
        assertEquals(Long.toString(tripId), JsonPath.read(message, "$.tripId"));
        assertEquals(1, (int) JsonPath.read(message, "$.payloadVersion"));
        assertFalse(message.contains("endpoint"));

        // 같은 알림을 다시 처리해도 같은 구독으로 또 보내지 않는다(unique + SENT).
        dispatcher.processDue();
        assertEquals(1, PUSH_SERVICE.requests().size());
    }

    @Test
    void goneSubscriptionIsDeletedAndRecorded() throws Exception {
        String subscriptionId = register(bearer, PUSH_SERVICE.newSubscription());
        enableWebPush(bearer, true);
        PUSH_SERVICE.respondWith(request -> WebPushMockServer.Response.of(410));
        long tripId = insertTrip(userId, today(), today(), null);

        dailyReportService.generateFor(tripId, today());

        long notificationId = notificationId(tripId);
        await(() -> "SUBSCRIPTION_GONE".equals(deliveryStatus(notificationId)));
        Map<String, Object> delivery = delivery(notificationId);
        assertNull(delivery.get("push_subscription_id"));
        assertEquals(410, ((Number) delivery.get("last_status_code")).intValue());
        assertEquals("HTTP_410", delivery.get("last_error_code"));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE id = ?", Long.class, Long.parseLong(subscriptionId)));
        // 인앱 알림은 그대로 남는다.
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE id = ?", Long.class, notificationId));
    }

    @Test
    void transientFailureIsRetriedWithBackoff() throws Exception {
        register(bearer, PUSH_SERVICE.newSubscription());
        enableWebPush(bearer, true);
        AtomicInteger calls = new AtomicInteger();
        PUSH_SERVICE.respondWith(request -> calls.incrementAndGet() == 1
                ? new WebPushMockServer.Response(503, "1")
                : WebPushMockServer.Response.of(201));
        long tripId = insertTrip(userId, today(), today(), null);
        Instant before = Instant.now();

        dailyReportService.generateFor(tripId, today());

        long notificationId = notificationId(tripId);
        await(() -> "RETRY_WAIT".equals(deliveryStatus(notificationId)));
        Map<String, Object> waiting = delivery(notificationId);
        assertEquals(1, ((Number) waiting.get("attempt_count")).intValue());
        assertEquals("HTTP_503", waiting.get("last_error_code"));
        // 첫 백오프는 1분(Retry-After 1초보다 길다).
        Instant next = jdbcTemplate.queryForObject(
                "SELECT next_attempt_at FROM notification_deliveries WHERE notification_id = ?",
                Timestamp.class, notificationId).toInstant();
        assertTrue(next.isAfter(before.plus(Duration.ofSeconds(55))), "next=" + next);

        // 아직 차례가 아니면 보내지 않는다.
        dispatcher.processDue();
        assertEquals(1, calls.get());

        makeDue(notificationId);
        dispatcher.processDue();
        Map<String, Object> sent = delivery(notificationId);
        assertEquals("SENT", sent.get("status"));
        assertEquals(2, ((Number) sent.get("attempt_count")).intValue());
        assertEquals(2, calls.get());
    }

    @Test
    void retriesStopAfterMaxAttempts() throws Exception {
        register(bearer, PUSH_SERVICE.newSubscription());
        enableWebPush(bearer, true);
        PUSH_SERVICE.respondWith(request -> WebPushMockServer.Response.of(500));
        long tripId = insertTrip(userId, today(), today(), null);

        dailyReportService.generateFor(tripId, today());

        long notificationId = notificationId(tripId);
        await(() -> "RETRY_WAIT".equals(deliveryStatus(notificationId)));
        for (int attempt = 2; attempt <= 5; attempt++) {
            makeDue(notificationId);
            dispatcher.processDue();
        }
        Map<String, Object> failed = delivery(notificationId);
        assertEquals("FAILED_PERMANENT", failed.get("status"));
        assertEquals(5, ((Number) failed.get("attempt_count")).intValue());
        assertEquals("HTTP_500", failed.get("last_error_code"));
        assertNull(failed.get("next_attempt_at"));
        assertEquals(5, PUSH_SERVICE.requests().size());

        makeDue(notificationId);
        dispatcher.processDue();
        assertEquals(5, PUSH_SERVICE.requests().size());
    }

    @Test
    void unreachablePushServiceDoesNotBreakNotificationCreation() throws Exception {
        WebPushMockServer.Subscription browser = PUSH_SERVICE.newSubscription();
        // 열려 있지 않은 포트: 연결 실패(NETWORK_ERROR)는 일시 오류로 재시도한다.
        String closedEndpoint = "http://127.0.0.1:9/push/" + java.util.UUID.randomUUID();
        mockMvc.perform(put("/api/v1/users/me/push-subscriptions")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(closedEndpoint, browser.p256dh(), browser.auth(), null)))
                .andExpect(status().isCreated());
        enableWebPush(bearer, true);
        long tripId = insertTrip(userId, today(), today(), null);

        assertTrue(dailyReportService.generateFor(tripId, today()));

        long notificationId = notificationId(tripId);
        await(() -> "RETRY_WAIT".equals(deliveryStatus(notificationId)));
        assertEquals("NETWORK_ERROR", delivery(notificationId).get("last_error_code"));
        mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(notificationId)));
    }

    @Test
    void savingExpensePushesOneBudgetExceededAlertWithoutReport() throws Exception {
        register(bearer, PUSH_SERVICE.newSubscription());
        enableWebPush(bearer, true);
        // 어제 지출이라 오늘 권장액은 판정하지 않는다. 80%와 100%를 한 번에 넘는다.
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));

        mockMvc.perform(post("/api/v1/trips/" + tripId + "/expenses")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":60000,\"spentOn\":\""
                                + today().minusDays(1) + "\"}"))
                .andExpect(status().isCreated());
        awaitBudgetAlerts();

        long notificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM notifications WHERE trip_id = ?", Long.class, tripId);
        await(() -> "SENT".equals(deliveryStatus(notificationId)));
        assertEquals(1, PUSH_SERVICE.requests().size());
        Map<String, Object> message = JsonPath.read(PUSH_SERVICE.decrypt(PUSH_SERVICE.requests().get(0)), "$");
        assertEquals("BUDGET_EXCEEDED", message.get("type"));
        assertEquals(Long.toString(tripId), message.get("tripId"));
        assertTrue(message.containsKey("reportId"), "required by WebPushMessage");
        assertNull(message.get("reportId"));
    }

    @Test
    void nothingIsSentWhenWebPushIsOff() throws Exception {
        register(bearer, PUSH_SERVICE.newSubscription());
        enableWebPush(bearer, false);
        long tripId = insertTrip(userId, today(), today(), null);

        dailyReportService.generateFor(tripId, today());
        long notificationId = notificationId(tripId);
        Thread.sleep(300);

        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_deliveries WHERE notification_id = ?", Long.class, notificationId));
        assertTrue(PUSH_SERVICE.requests().isEmpty());
    }

    private String register(String authorization, WebPushMockServer.Subscription browser) throws Exception {
        String response = mockMvc.perform(put("/api/v1/users/me/push-subscriptions")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscriptionJson(browser.endpoint(), browser.p256dh(), browser.auth(), null)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.id");
    }

    private void enableWebPush(String authorization, boolean enabled) throws Exception {
        mockMvc.perform(put("/api/v1/users/me/notification-preferences")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyReportInAppEnabled\":true,\"budget80Enabled\":true,"
                                + "\"budgetExceededEnabled\":true,\"dailyTargetExceededEnabled\":true,"
                                + "\"webPushEnabled\":" + enabled + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webPushEnabled").value(enabled))
                .andExpect(jsonPath("$.timeZone", containsString("Seoul")));
    }

    private long notificationId(long tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM notifications WHERE trip_id = ? AND type = 'DAILY_REPORT'", Long.class, tripId);
    }

    private String deliveryStatus(long notificationId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "SELECT status FROM notification_deliveries WHERE notification_id = ?", String.class, notificationId);
        return statuses.isEmpty() ? null : statuses.get(0);
    }

    private Map<String, Object> delivery(long notificationId) {
        return jdbcTemplate.queryForMap(
                "SELECT * FROM notification_deliveries WHERE notification_id = ?", notificationId);
    }

    private void makeDue(long notificationId) {
        jdbcTemplate.update(
                "UPDATE notification_deliveries SET next_attempt_at = ? WHERE notification_id = ? "
                        + "AND next_attempt_at IS NOT NULL",
                Timestamp.from(Instant.now().minusSeconds(1)), notificationId);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition was not met in time.");
            }
            Thread.sleep(50);
        }
    }

    private static String subscriptionJson(String endpoint, String p256dh, String auth, Long expirationTime) {
        return "{\"endpoint\":\"" + endpoint + "\",\"expirationTime\":" + expirationTime
                + ",\"keys\":{\"p256dh\":\"" + p256dh + "\",\"auth\":\"" + auth + "\"}}";
    }

    private static WebPushMockServer startServer() {
        try {
            return new WebPushMockServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static WebPushMockServer.VapidKeys vapidKeys() {
        try {
            return WebPushMockServer.generateVapidKeys();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
