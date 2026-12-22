package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.service.DailyReportService;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
 * 여행 공유(결정 D48)의 역할별 권한 표. 여행 ID를 경로에 받는 모든 엔드포인트를 만든 사람, 멤버, 남으로 부른다.
 * <ul>
 *   <li>만든 사람: 모두 허용</li>
 *   <li>멤버: 조회와 함께 편집은 허용, 여행 정보 수정·삭제·결산·재개와 남이 올린 영수증의 취소·사진 삭제는 403</li>
 *   <li>남: 모두 404(TRIP-9)</li>
 * </ul>
 * "허용"은 권한 검사를 통과했다는 뜻이라 403과 404만 아니면 된다(기능이 꺼진 503 등은 권한과 무관). 쓰기 요청은 서로의 결과에
 * 영향을 주지 않도록 요청마다 새 여행을 만든다.
 */
class TripRoleAccessIntegrationTest extends ApiIntegrationTestSupport {
    private static final String ATTRACTION_KEY = "it-trip-role-access";

    @Autowired
    private ReceiptImageStorage storage;

    @Autowired
    private DailyReportService dailyReportService;

    private long strangerId;
    private String strangerBearer;
    private long attractionId;

    private enum Role { OWNER, EDITOR, STRANGER }

    private enum Rule {
        /** 만든 사람과 멤버 */
        MEMBERS,
        /** 만든 사람만, 멤버는 403 */
        OWNER_ONLY
    }

    @BeforeEach
    void prepare() {
        strangerId = insertUser();
        strangerBearer = bearerFor(strangerId);
        jdbcTemplate.update(
                """
                INSERT IGNORE INTO attractions
                    (external_content_id, external_content_type, region_id, name, synced_at, created_at, updated_at)
                SELECT ?, '12', MIN(id), 'it-role', NOW(), NOW(), NOW() FROM regions
                """,
                ATTRACTION_KEY);
        attractionId = jdbcTemplate.queryForObject(
                "SELECT id FROM attractions WHERE external_content_id = ?", Long.class, ATTRACTION_KEY);
    }

    @Test
    void everyTripScopedEndpointFollowsTheRoleTable() {
        List<Executable> checks = new ArrayList<>();
        for (Endpoint endpoint : endpoints()) {
            for (Role role : Role.values()) {
                checks.add(() -> check(endpoint, role));
            }
        }
        assertAll(checks);
    }

    @Test
    void memberSeesSharedTripInListButStrangerDoesNot() throws Exception {
        Fixture f = fixture();
        assertTrue(tripIds(otherBearer).contains(Long.toString(f.tripId())));
        assertTrue(tripIds(bearer).contains(Long.toString(f.tripId())));
        assertEquals(List.of(), tripIds(strangerBearer));
    }

    @Test
    void expenseRecordsWhoWroteIt() throws Exception {
        Fixture f = fixture();
        String body = "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today() + "\"}";
        String location = mockMvc.perform(json(post("/api/v1/trips/" + f.tripId() + "/expenses"), otherBearer, body)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        long expenseId = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
        assertEquals(List.of(java.util.Map.of("recorded_by_user_id", otherUserId, "recorded_by_tracked", true)),
                jdbcTemplate.queryForList(
                        "SELECT recorded_by_user_id, recorded_by_tracked FROM expenses WHERE id = ?", expenseId));
        // 이 기능 전에 만든 지출은 기록한 사람을 모른다.
        assertEquals(Boolean.FALSE, jdbcTemplate.queryForObject(
                "SELECT recorded_by_tracked FROM expenses WHERE id = ?", Boolean.class, f.expenseId()));
    }

    /** 여행을 지우면 멤버의 그 여행 챗봇 대화도 지우고 대기 중 초대는 취소한다. 멤버의 다른 대화는 남는다. */
    @Test
    void deletingTripRemovesEveryMembersConversationAndCancelsInvitations() throws Exception {
        Fixture f = fixture();
        long otherTrip = insertTrip(otherUserId, today(), today());
        for (long[] row : new long[][] {{userId, f.tripId()}, {otherUserId, f.tripId()}, {otherUserId, otherTrip}}) {
            jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, scope_trip_id, title, created_at,"
                    + " last_message_at) VALUES (?, ?, ?, 'it', NOW(3), NOW(3))", row[0], row[1], row[1]);
        }
        jdbcTemplate.update(
                """
                INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, invitee_user_id, pending_invitee_user_id,
                                              status, expires_at, created_at)
                VALUES (?, ?, 'USER', ?, ?, 'PENDING', NOW(3) + INTERVAL 7 DAY, NOW(3))
                """, f.tripId(), userId, strangerId, strangerId);

        mockMvc.perform(delete(trip(f)).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, version(f)))
                .andReturn();

        assertEquals(List.of(otherTrip), jdbcTemplate.queryForList(
                "SELECT trip_id FROM chat_conversations WHERE user_id IN (?, ?)", Long.class, userId, otherUserId));
        assertEquals(List.of(java.util.Map.of("status", "CANCELLED")), jdbcTemplate.queryForList(
                "SELECT status FROM trip_invitations WHERE trip_id = ? AND pending_invitee_user_id IS NULL", f.tripId()));
        mockMvc.perform(get(trip(f)).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
    }

    /** 중복 방지 키는 사람마다 따로다: 멤버가 받은 초과 알림이 만든 사람의 80% 알림을 막지 않는다(V21). */
    @Test
    void anotherUsersAlertKeyDoesNotSuppressOwnersAlert() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        insertMember(tripId, otherUserId);
        jdbcTemplate.update(
                """
                INSERT INTO notifications (user_id, trip_id, type, dedupe_key, title, body, payload, created_at)
                VALUES (?, ?, 'BUDGET_EXCEEDED', ?, 't', 'b', '{}', NOW(3))
                """, otherUserId, tripId, "trip:" + tripId + ":budget:v0:threshold:100");

        mockMvc.perform(json(post("/api/v1/trips/" + tripId + "/expenses"), otherBearer,
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":45000,\"spentOn\":\"" + today() + "\"}")
                .header("Idempotency-Key", UUID.randomUUID().toString())).andReturn();
        awaitBudgetAlerts();

        assertEquals(List.of("BUDGET_80_PERCENT"), jdbcTemplate.queryForList(
                "SELECT type FROM notifications WHERE user_id = ? AND trip_id = ? AND type LIKE 'BUDGET%'",
                String.class, userId, tripId));
    }

    /** 멤버도 그 여행의 작업 결과를 같은 키로 확인할 수 있고, 남은 404다. */
    @Test
    void memberCanLookUpOwnOperationOnSharedTrip() throws Exception {
        Fixture f = fixture();
        String key = UUID.randomUUID().toString();
        mockMvc.perform(json(post(trip(f) + "/expenses"), otherBearer,
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today() + "\"}")
                .header("Idempotency-Key", key)).andReturn();
        String scope = "expense.create:trip:" + f.tripId();

        String body = mockMvc.perform(get("/api/v1/idempotency-operations/" + key).param("operationScope", scope)
                        .header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andReturn().getResponse().getContentAsString();
        assertEquals("SUCCEEDED", JsonPath.read(body, "$.state"));
        assertEquals(404, mockMvc.perform(get("/api/v1/idempotency-operations/" + key).param("operationScope", scope)
                        .header(HttpHeaders.AUTHORIZATION, strangerBearer))
                .andReturn().getResponse().getStatus());
    }

    private void check(Endpoint endpoint, Role role) throws Exception {
        Fixture f = fixture();
        String auth = switch (role) {
            case OWNER -> bearer;
            case EDITOR -> otherBearer;
            case STRANGER -> strangerBearer;
        };
        MockHttpServletResponse response = mockMvc.perform(endpoint.request().apply(f).apply(auth))
                .andReturn().getResponse();
        String label = endpoint.name() + " as " + role + ": " + response.getStatus() + " " + response.getContentAsString();
        int expected = switch (role) {
            case OWNER -> 0;
            case EDITOR -> endpoint.rule() == Rule.OWNER_ONLY ? 403 : 0;
            case STRANGER -> 404;
        };
        if (expected == 0) {
            assertTrue(response.getStatus() != 403 && response.getStatus() != 404 && response.getStatus() < 500
                    || response.getStatus() == 503, label);
            return;
        }
        assertEquals(expected, response.getStatus(), label);
        assertEquals(expected == 403 ? "TRIP_PERMISSION_DENIED" : "RESOURCE_NOT_FOUND",
                JsonPath.read(response.getContentAsString(), "$.code"), label);
    }

    /** 만든 사람(userId)의 진행 중 여행. otherUserId는 멤버다. 영수증은 만든 사람과 멤버가 하나씩 올렸다. */
    private Fixture fixture() {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        insertMember(tripId, otherUserId);
        long placeId = insertPlace(tripId, "place-" + UUID.randomUUID(), null);
        long expenseId = insertExpense(tripId, placeId, "food", 1_000, today());
        dailyReportService.generateFor(tripId, today());
        long ownerReceipt = insertReceipt(userId, tripId, "REVIEW_REQUIRED");
        long memberReceipt = insertReceipt(otherUserId, tripId, "REVIEW_REQUIRED");
        long failedReceipt = insertReceipt(userId, tripId, "FAILED");
        return new Fixture(tripId, placeId, expenseId, ownerReceipt, memberReceipt, failedReceipt);
    }

    private long insertReceipt(long uploaderId, long tripId, String status) {
        String key = "receipts/" + UUID.randomUUID() + ".png";
        storage.store(key, png());
        jdbcTemplate.update(
                """
                INSERT INTO receipts
                    (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status, merchant_name,
                     transaction_date, currency, total_amount, uploaded_at, image_expires_at)
                VALUES (?, ?, ?, 'image/png', 10, ?, ?, 'it', ?, 'KRW', 1000, ?, ?)
                """,
                uploaderId, tripId, key, randomHash(), status, java.sql.Date.valueOf(today()), Timestamp.from(Instant.now()),
                Timestamp.from(Instant.now().plusSeconds(3600)));
        return jdbcTemplate.queryForObject("SELECT id FROM receipts WHERE storage_key = ?", Long.class, key);
    }

    private static byte[] randomHash() {
        byte[] hash = new byte[32];
        new java.security.SecureRandom().nextBytes(hash);
        return hash;
    }

    private List<String> tripIds(String auth) throws Exception {
        return JsonPath.read(mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, auth))
                .andReturn().getResponse().getContentAsString(), "$.items[*].id");
    }

    private List<Endpoint> endpoints() {
        String today = today().toString();
        List<Endpoint> list = new ArrayList<>();
        // 여행
        list.add(members("GET trip", f -> auth -> get(trip(f)).header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(owner("PATCH trip", f -> auth -> json(patch(trip(f)), auth, "{\"name\":\"renamed\"}")
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(owner("DELETE trip", f -> auth -> delete(trip(f)).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(owner("POST trip complete", f -> auth -> post(trip(f) + "/complete")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(owner("POST trip reopen", f -> auth -> post(trip(f) + "/reopen")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        // 장소
        list.add(members("GET places", f -> auth -> get(trip(f) + "/places").header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("POST place", f -> auth -> json(post(trip(f) + "/places"), auth,
                        "{\"attractionId\":\"" + attractionId + "\"}")
                .header("Idempotency-Key", UUID.randomUUID().toString())));
        list.add(members("PATCH place", f -> auth -> json(patch(place(f)), auth, "{\"sortOrder\":5}")
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(members("DELETE place", f -> auth -> delete(place(f)).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(members("GET place fees", f -> auth -> get(trip(f) + "/place-fees").param("from", today)
                .param("to", today).header(HttpHeaders.AUTHORIZATION, auth)));
        // 예산
        list.add(members("GET budget", f -> auth -> get(trip(f) + "/budget").header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("PUT budget", f -> auth -> json(put(trip(f) + "/budget"), auth,
                        "{\"budget\":1,\"commonCosts\":{}}")
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(members("PUT place budget", f -> auth -> json(put(place(f) + "/budget"), auth, "{\"plannedCost\":1}")
                .header(HttpHeaders.IF_MATCH, version(f))));
        list.add(members("POST transport additions", f -> auth -> json(post(trip(f) + "/budget/transport-additions"),
                        auth, "{\"items\":[{\"mode\":\"TRAIN\",\"source\":\"MANUAL\",\"amount\":1}]}")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header(HttpHeaders.IF_MATCH, version(f))));
        // 지출(남이 기록한 것도 멤버가 고치고 지운다)
        list.add(members("GET expenses", f -> auth -> get(trip(f) + "/expenses")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("POST expense", f -> auth -> json(post(trip(f) + "/expenses"), auth,
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today + "\"}")
                .header("Idempotency-Key", UUID.randomUUID().toString())));
        list.add(members("GET expense", f -> auth -> get(expense(f)).header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("PATCH expense", f -> auth -> json(patch(expense(f)), auth, "{\"amount\":999}")
                .header(HttpHeaders.IF_MATCH, quoted(0))));
        list.add(members("DELETE expense", f -> auth -> delete(expense(f)).header(HttpHeaders.AUTHORIZATION, auth)
                .header(HttpHeaders.IF_MATCH, quoted(0))));
        // 리포트
        list.add(members("GET reports", f -> auth -> get(trip(f) + "/reports").header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("GET report summary", f -> auth -> get(trip(f) + "/reports/summary")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("GET daily report", f -> auth -> get(trip(f) + "/reports/daily").param("date", today)
                .header(HttpHeaders.AUTHORIZATION, auth)));
        // 영수증
        list.add(members("GET receipts", f -> auth -> get(trip(f) + "/receipts")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("POST receipt", f -> auth -> upload(trip(f) + "/receipts", auth)));
        list.add(members("GET receipt", f -> auth -> get(receipt(f, f.ownerReceipt()))
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("POST receipt retry", f -> auth -> post(receipt(f, f.failedReceipt()) + "/retry")
                .header(HttpHeaders.AUTHORIZATION, auth).header("Idempotency-Key", UUID.randomUUID().toString())));
        list.add(members("POST receipt confirm", f -> auth -> json(post(receipt(f, f.ownerReceipt()) + "/confirm"),
                        auth, "{\"amount\":1000,\"spentOn\":\"" + today + "\",\"category\":\"food\",\"tripPlaceId\":null}")
                .header("Idempotency-Key", UUID.randomUUID().toString())));
        list.add(members("GET receipt image", f -> auth -> get(receipt(f, f.ownerReceipt()) + "/image")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(owner("DELETE owner's receipt image", f -> auth -> delete(receipt(f, f.ownerReceipt()) + "/image")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(owner("DELETE owner's receipt", f -> auth -> delete(receipt(f, f.ownerReceipt()))
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("DELETE member's receipt image", f -> auth -> delete(receipt(f, f.memberReceipt()) + "/image")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("DELETE member's receipt", f -> auth -> delete(receipt(f, f.memberReceipt()))
                .header(HttpHeaders.AUTHORIZATION, auth)));
        // 멤버(만든 사람이 나가면 409는 권한 통과로 본다)
        list.add(members("GET members", f -> auth -> get(trip(f) + "/members").header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(members("DELETE members/me", f -> auth -> delete(trip(f) + "/members/me")
                .header(HttpHeaders.AUTHORIZATION, auth)));
        list.add(owner("DELETE member", f -> auth -> delete(trip(f) + "/members/" + otherUserId)
                .header(HttpHeaders.AUTHORIZATION, auth)));
        // 초대 엔드포인트(만든 사람만)는 기능이 꺼지면 503이 먼저라 켠 상태의
        // TripInvitationIntegrationTest.invitationEndpointsAreOwnerOnly가 같은 표를 시험한다.
        // 챗봇에서 여행 고르기(대화는 각자)
        list.add(members("GET chat conversations of trip", f -> auth -> get("/api/v1/chat/conversations")
                .param("tripId", Long.toString(f.tripId())).header(HttpHeaders.AUTHORIZATION, auth)));
        return list;
    }

    private String version(Fixture f) {
        return quoted(tripVersion(f.tripId()));
    }

    private static String trip(Fixture f) {
        return "/api/v1/trips/" + f.tripId();
    }

    private static String place(Fixture f) {
        return trip(f) + "/places/" + f.placeId();
    }

    private static String expense(Fixture f) {
        return trip(f) + "/expenses/" + f.expenseId();
    }

    private static String receipt(Fixture f, long receiptId) {
        return trip(f) + "/receipts/" + receiptId;
    }

    private static Endpoint members(String name, Function<Fixture, Function<String, RequestBuilder>> request) {
        return new Endpoint(name, Rule.MEMBERS, request);
    }

    private static Endpoint owner(String name, Function<Fixture, Function<String, RequestBuilder>> request) {
        return new Endpoint(name, Rule.OWNER_ONLY, request);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String auth, String body) {
        return builder.header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static RequestBuilder upload(String path, String auth) {
        return multipart(path)
                .file(new MockMultipartFile("file", "receipt.png", "image/png", png()))
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private static byte[] png() {
        try {
            BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, (int) (Math.random() * 0xFFFFFF));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Fixture(
            long tripId, long placeId, long expenseId, long ownerReceipt, long memberReceipt, long failedReceipt) {
    }

    private record Endpoint(String name, Rule rule, Function<Fixture, Function<String, RequestBuilder>> request) {
    }
}
