package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.service.DailyReportService;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * TRIP-9: 다른 사용자의 여행과 그 하위 리소스에 접근하면 403이 아니라 404 Problem을 받는다.
 * 소프트 삭제된 여행도 소유자에게 404이며, 거부된 요청은 데이터를 바꾸지 않는다.
 */
class OwnershipIsolationIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private DailyReportService dailyReportService;

    private Fixture owner;

    @BeforeEach
    void createOwnerResources() throws Exception {
        owner = createFixture(userId, bearer);
    }

    @Test
    void otherUserGetsNotFoundProblemOnEveryTripScopedEndpoint() throws Exception {
        Snapshot before = snapshot(owner);

        assertAllNotFound(tripScopedEndpoints(owner), otherBearer);

        assertEquals(before, snapshot(owner), "비소유 요청이 소유자 데이터를 바꾸면 안 된다");
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trips WHERE user_id = ?", Long.class, otherUserId));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM receipts WHERE user_id = ?", Long.class, otherUserId));
    }

    @Test
    void notFoundForOtherUsersTripIsIndistinguishableFromMissingTrip() throws Exception {
        long missingTripId = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(id), 0) + 1000 FROM trips", Long.class);
        for (String suffix : List.of("", "/places", "/budget", "/expenses", "/reports", "/reports/summary", "/receipts")) {
            MockHttpServletResponse foreign = mockMvc.perform(
                    get("/api/v1/trips/" + owner.tripId() + suffix).header(HttpHeaders.AUTHORIZATION, otherBearer))
                    .andReturn().getResponse();
            MockHttpServletResponse missing = mockMvc.perform(
                    get("/api/v1/trips/" + missingTripId + suffix).header(HttpHeaders.AUTHORIZATION, otherBearer))
                    .andReturn().getResponse();
            assertEquals(missing.getStatus(), foreign.getStatus(), suffix);
            Map<String, Object> foreignBody = JsonPath.read(foreign.getContentAsString(), "$");
            Map<String, Object> missingBody = JsonPath.read(missing.getContentAsString(), "$");
            foreignBody.remove("instance");
            missingBody.remove("instance");
            foreignBody.remove("traceId");
            missingBody.remove("traceId");
            assertEquals(missingBody, foreignBody, suffix);
        }
    }

    @Test
    void ownerGetsNotFoundOnEveryEndpointAfterTripIsSoftDeleted() throws Exception {
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", owner.tripId());
        Snapshot before = snapshot(owner);

        assertAllNotFound(tripScopedEndpoints(owner), bearer);

        assertEquals(before, snapshot(owner), "삭제된 여행에 대한 요청이 데이터를 바꾸면 안 된다");
    }

    @Test
    void subResourceIdsOfAnotherUsersTripAreNotFoundThroughOwnTrip() throws Exception {
        Fixture other = createFixture(otherUserId, otherBearer);
        Snapshot before = snapshot(owner);
        // 다른 사용자가 자기 여행 경로에 소유자의 장소·소비·영수증 ID를 넣어 요청한다.
        Fixture crossed = new Fixture(
                other.tripId(),
                owner.placeId(),
                owner.expenseId(),
                owner.reviewReceiptId(),
                owner.failedReceiptId(),
                other.notificationId());

        List<Endpoint> subResources = tripScopedEndpoints(crossed).stream()
                .filter(Endpoint::subResource)
                .toList();
        assertAllNotFound(subResources, otherBearer);

        assertEquals(before, snapshot(owner));
    }

    @Test
    void otherUserCannotReadOrMarkOwnersNotification() throws Exception {
        String path = "/api/v1/notifications/" + owner.notificationId();
        assertAllNotFound(List.of(
                new Endpoint("GET notification", false, auth -> get(path).header(HttpHeaders.AUTHORIZATION, auth)),
                new Endpoint("PATCH notification read", false,
                        auth -> patch(path + "/read").header(HttpHeaders.AUTHORIZATION, auth))), otherBearer);
        assertNull(jdbcTemplate.queryForObject(
                "SELECT read_at FROM notifications WHERE id = ?", Timestamp.class, owner.notificationId()));
    }

    /** 여행 ID를 경로에 받는 모든 엔드포인트. 소유자라면 성공할 수 있는 정상 요청으로 구성한다. */
    private List<Endpoint> tripScopedEndpoints(Fixture f) {
        String trip = "/api/v1/trips/" + f.tripId();
        String place = trip + "/places/" + f.placeId();
        String expense = trip + "/expenses/" + f.expenseId();
        String review = trip + "/receipts/" + f.reviewReceiptId();
        String failed = trip + "/receipts/" + f.failedReceiptId();
        String version = quoted(tripVersionAnyState(owner.tripId()));
        String expenseVersion = quoted(0);
        String today = today().toString();
        List<Endpoint> endpoints = new ArrayList<>();
        // 여행
        endpoints.add(trip("GET trip", auth -> get(trip).header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("PATCH trip", auth -> json(patch(trip), auth, "{\"name\":\"hijacked\"}")
                .header(HttpHeaders.IF_MATCH, version)));
        endpoints.add(trip("DELETE trip", auth -> delete(trip).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, version)));
        endpoints.add(trip("POST trip complete", auth -> post(trip + "/complete").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("POST trip reopen", auth -> post(trip + "/reopen").header(HttpHeaders.AUTHORIZATION, auth)));
        // 저장 장소
        endpoints.add(trip("GET places", auth -> get(trip + "/places").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("POST place", auth -> json(post(trip + "/places"), auth, "{\"attractionId\":\"1\"}")
                .header("Idempotency-Key", newKey())));
        endpoints.add(sub("PATCH place", auth -> json(patch(place), auth, "{\"sortOrder\":5}")
                .header(HttpHeaders.IF_MATCH, version)));
        endpoints.add(sub("DELETE place", auth -> delete(place).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, version)));
        // 예산·장소 예산
        endpoints.add(trip("GET budget", auth -> get(trip + "/budget").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("PUT budget", auth -> json(put(trip + "/budget"), auth, "{\"budget\":1,\"commonCosts\":{}}")
                .header(HttpHeaders.IF_MATCH, version)));
        endpoints.add(sub("PUT place budget", auth -> json(put(place + "/budget"), auth, "{\"plannedCost\":1}")
                .header(HttpHeaders.IF_MATCH, version)));
        // 소비
        endpoints.add(trip("GET expenses", auth -> get(trip + "/expenses").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("POST expense", auth -> json(post(trip + "/expenses"), auth,
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today + "\"}")
                .header("Idempotency-Key", newKey())));
        endpoints.add(sub("GET expense", auth -> get(expense).header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(sub("PATCH expense", auth -> json(patch(expense), auth, "{\"amount\":999}")
                .header(HttpHeaders.IF_MATCH, expenseVersion)));
        endpoints.add(sub("DELETE expense", auth -> delete(expense).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, expenseVersion)));
        // 리포트
        endpoints.add(trip("GET reports", auth -> get(trip + "/reports").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("GET report summary",
                auth -> get(trip + "/reports/summary").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("GET daily report", auth -> get(trip + "/reports/daily").param("date", today)
                .header(HttpHeaders.AUTHORIZATION, auth)));
        // 영수증
        endpoints.add(trip("GET receipts", auth -> get(trip + "/receipts").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(trip("POST receipt", auth -> upload(trip + "/receipts", auth)));
        endpoints.add(sub("GET receipt", auth -> get(review).header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(sub("POST receipt retry", auth -> post(failed + "/retry").header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", newKey())));
        endpoints.add(sub("POST receipt confirm", auth -> json(post(review + "/confirm"), auth,
                        "{\"amount\":1000,\"spentOn\":\"" + today + "\",\"category\":\"food\",\"tripPlaceId\":null}")
                .header("Idempotency-Key", newKey())));
        endpoints.add(sub("GET receipt image", auth -> get(review + "/image").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(sub("DELETE receipt image",
                auth -> delete(review + "/image").header(HttpHeaders.AUTHORIZATION, auth)));
        endpoints.add(sub("DELETE receipt", auth -> delete(review).header(HttpHeaders.AUTHORIZATION, auth)));
        return endpoints;
    }

    private void assertAllNotFound(List<Endpoint> endpoints, String auth) {
        List<Executable> checks = new ArrayList<>();
        for (Endpoint endpoint : endpoints) {
            checks.add(() -> {
                MockHttpServletResponse response = mockMvc.perform(endpoint.request().apply(auth))
                        .andReturn().getResponse();
                assertEquals(404, response.getStatus(), endpoint.name() + " status: " + response.getContentAsString());
                assertTrue(
                        response.getContentType() != null
                                && response.getContentType().startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE),
                        endpoint.name() + " content type: " + response.getContentType());
                String body = response.getContentAsString();
                assertEquals("RESOURCE_NOT_FOUND", JsonPath.read(body, "$.code"), endpoint.name());
                assertEquals(404, (int) JsonPath.read(body, "$.status"), endpoint.name());
            });
        }
        assertAll(checks);
    }

    private Fixture createFixture(long ownerId, String ownerBearer) throws Exception {
        long tripId = insertTrip(ownerId, today().minusDays(1), today().plusDays(1));
        long placeId = insertPlace(tripId, "place-" + UUID.randomUUID(), null);
        long expenseId = insertExpense(tripId, placeId, "food", 1_000, today());
        dailyReportService.generateFor(tripId, today());
        long reviewReceiptId = uploadReady(tripId, ownerBearer);
        long failedReceiptId = uploadReady(tripId, ownerBearer);
        jdbcTemplate.update("UPDATE receipts SET status = 'FAILED' WHERE id = ?", failedReceiptId);
        long notificationId = insertNotification(ownerId, tripId);
        return new Fixture(tripId, placeId, expenseId, reviewReceiptId, failedReceiptId, notificationId);
    }

    private long insertNotification(long ownerId, long tripId) {
        String dedupeKey = "it-" + UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO notifications (user_id, trip_id, type, title, body, dedupe_key, payload, created_at)
                VALUES (?, ?, 'DAILY_REPORT', 'title', 'body', ?, '{}', ?)
                """,
                ownerId, tripId, dedupeKey, Timestamp.from(Instant.now()));
        return jdbcTemplate.queryForObject(
                "SELECT id FROM notifications WHERE dedupe_key = ?", Long.class, dedupeKey);
    }

    private long uploadReady(long tripId, String auth) throws Exception {
        String location = mockMvc.perform(upload("/api/v1/trips/" + tripId + "/receipts", auth))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        long receiptId = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
        for (int attempt = 0; attempt < 50; attempt++) {
            String status = jdbcTemplate.queryForObject("SELECT status FROM receipts WHERE id = ?", String.class, receiptId);
            if ("REVIEW_REQUIRED".equals(status)) {
                return receiptId;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("receipt " + receiptId + " did not reach REVIEW_REQUIRED");
    }

    private Snapshot snapshot(Fixture f) {
        return new Snapshot(
                jdbcTemplate.queryForList(
                        "SELECT name, budget, data_version, completed_at, deleted_at FROM trips WHERE id = ?",
                        f.tripId()).toString(),
                jdbcTemplate.queryForList(
                        "SELECT id, planned_cost, visited_on, sort_order, removed_at FROM trip_places WHERE trip_id = ?"
                                + " ORDER BY id",
                        f.tripId()).toString(),
                jdbcTemplate.queryForList(
                        "SELECT id, amount, version, deleted_at FROM expenses WHERE trip_id = ? ORDER BY id",
                        f.tripId()).toString(),
                jdbcTemplate.queryForList(
                        "SELECT id, status, expense_id, image_deleted_at FROM receipts WHERE trip_id = ? ORDER BY id",
                        f.tripId()).toString(),
                jdbcTemplate.queryForList(
                        "SELECT id, read_at FROM notifications WHERE id = ?", f.notificationId()).toString());
    }

    private long tripVersionAnyState(long tripId) {
        return jdbcTemplate.queryForObject("SELECT data_version FROM trips WHERE id = ?", Long.class, tripId);
    }

    private static Endpoint trip(String name, Function<String, RequestBuilder> request) {
        return new Endpoint(name, false, request);
    }

    private static Endpoint sub(String name, Function<String, RequestBuilder> request) {
        return new Endpoint(name, true, request);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String auth, String body) {
        return builder.header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static RequestBuilder upload(String path, String auth) {
        try {
            BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, (int) (Math.random() * 0xFFFFFF));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return multipart(path)
                    .file(new MockMultipartFile("file", "receipt.png", "image/png", out.toByteArray()))
                    .header(HttpHeaders.AUTHORIZATION, auth)
                    .header("Idempotency-Key", newKey());
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private record Fixture(
            long tripId,
            long placeId,
            long expenseId,
            long reviewReceiptId,
            long failedReceiptId,
            long notificationId) {
    }

    private record Endpoint(String name, boolean subResource, Function<String, RequestBuilder> request) {
    }

    private record Snapshot(String trip, String places, String expenses, String receipts, String notification) {
    }
}
