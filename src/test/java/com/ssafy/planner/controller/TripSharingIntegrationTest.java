package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 여행 함께 쓰기(결정 D48)를 끈 상태: 켜짐 확인, 응답의 새 필드, 멤버 목록, 나가기, 내보내기, 꺼졌을 때의 503과 정리.
 * 기본값은 켜짐이므로 여기서 끈다(TRIP_SHARING_ENABLED=false와 같다). otherUserId가 멤버다.
 */
@TestPropertySource(properties = "ssafy.trip-sharing.enabled=false")
class TripSharingIntegrationTest extends ApiIntegrationTestSupport {
    @AfterEach
    void dropQueuedImages() {
        jdbcTemplate.update("DELETE FROM receipt_image_deletions WHERE storage_key LIKE 'it-share/%'");
    }

    @Test
    void sharingCanBeTurnedOff() throws Exception {
        mockMvc.perform(get("/api/v1/trip-sharing").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.maxMembers").value(8))
                .andExpect(jsonPath("$.invitationValidDays").value(7));
        mockMvc.perform(get("/api/v1/trip-sharing")).andExpect(status().isUnauthorized());
    }

    @Test
    void tripShowsMyRoleOwnerAndMemberCount() throws Exception {
        long solo = insertTrip(userId, today(), today());
        long shared = insertTrip(userId, today(), today());
        insertMember(shared, otherUserId);
        jdbcTemplate.update("UPDATE users SET nickname = '지수', login_id = ? WHERE id = ?",
                "ji" + UUID.randomUUID(), userId);

        trip(solo, bearer).andExpect(jsonPath("$.myRole").value("OWNER")).andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.owner.state").value("USER"))
                .andExpect(jsonPath("$.owner.userId").value(Long.toString(userId)))
                .andExpect(jsonPath("$.owner.nickname").value("지수"))
                .andExpect(jsonPath("$.owner.loginIdMasked").value("ji***"));
        trip(shared, bearer).andExpect(jsonPath("$.myRole").value("OWNER")).andExpect(jsonPath("$.memberCount").value(2));
        trip(shared, otherBearer).andExpect(jsonPath("$.myRole").value("EDITOR"))
                .andExpect(jsonPath("$.owner.nickname").value("지수"));
        mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(shared)))
                .andExpect(jsonPath("$.items[0].myRole").value("EDITOR"))
                .andExpect(jsonPath("$.items[0].memberCount").value(2));
    }

    @Test
    void expenseShowsWhoRecordedItInThreeStates() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        insertMember(tripId, otherUserId);
        jdbcTemplate.update("UPDATE users SET nickname = '민호', login_id = ? WHERE id = ?",
                "mi" + UUID.randomUUID(), otherUserId);
        long recorded = insertExpense(tripId, null, "food", 1, today());
        long legacy = insertExpense(tripId, null, "food", 2, today());
        long withdrawn = insertExpense(tripId, null, "food", 3, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                otherUserId, recorded);
        jdbcTemplate.update("UPDATE expenses SET recorded_by_tracked = TRUE WHERE id = ?", withdrawn);

        expense(tripId, recorded).andExpect(jsonPath("$.recordedBy.state").value("USER"))
                .andExpect(jsonPath("$.recordedBy.userId").value(Long.toString(otherUserId)))
                .andExpect(jsonPath("$.recordedBy.nickname").value("민호"))
                .andExpect(jsonPath("$.recordedBy.loginIdMasked").value("mi***"));
        expense(tripId, legacy).andExpect(jsonPath("$.recordedBy.state").value("UNKNOWN"))
                .andExpect(jsonPath("$.recordedBy.nickname").isEmpty());
        expense(tripId, withdrawn).andExpect(jsonPath("$.recordedBy.state").value("WITHDRAWN"))
                .andExpect(jsonPath("$.recordedBy.userId").isEmpty());
    }

    @Test
    void receiptShowsUploaderAndWhetherICanDeleteIt() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        insertMember(tripId, otherUserId);
        long ownerReceipt = insertReceipt(userId, tripId, "REVIEW_REQUIRED");
        long memberReceipt = insertReceipt(otherUserId, tripId, "REVIEW_REQUIRED");

        receipt(tripId, ownerReceipt, otherBearer).andExpect(jsonPath("$.canDelete").value(false))
                .andExpect(jsonPath("$.uploadedBy.userId").value(Long.toString(userId)));
        receipt(tripId, memberReceipt, otherBearer).andExpect(jsonPath("$.canDelete").value(true));
        receipt(tripId, memberReceipt, bearer).andExpect(jsonPath("$.canDelete").value(true))
                .andExpect(jsonPath("$.uploadedBy.state").value("USER"));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/receipts").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.items[?(@.id == '" + ownerReceipt + "')].canDelete").value(false))
                .andExpect(jsonPath("$.items[?(@.id == '" + memberReceipt + "')].canDelete").value(true));
    }

    @Test
    void membersAreListedOwnerFirstThenByJoinTime() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long later = insertUser();
        insertMember(tripId, otherUserId);
        jdbcTemplate.update("INSERT INTO trip_members (trip_id, user_id, role, joined_at) VALUES (?, ?, 'EDITOR', ?)",
                tripId, later, Timestamp.from(Instant.now().plusSeconds(60)));
        insertInvitation(tripId, Instant.now().plusSeconds(3600));
        insertInvitation(tripId, Instant.now().minusSeconds(60));
        jdbcTemplate.update("UPDATE users SET nickname = '만든사람' WHERE id = ?", userId);

        members(tripId, bearer)
                .andExpect(jsonPath("$.items[*].userId").value(org.hamcrest.Matchers.contains(
                        Long.toString(userId), Long.toString(otherUserId), Long.toString(later))))
                .andExpect(jsonPath("$.items[*].role").value(org.hamcrest.Matchers.contains("OWNER", "EDITOR", "EDITOR")))
                .andExpect(jsonPath("$.items[0].me").value(true))
                .andExpect(jsonPath("$.items[1].me").value(false))
                .andExpect(jsonPath("$.items[0].loginIdMasked").value("it***"))
                .andExpect(jsonPath("$.maxMembers").value(8))
                .andExpect(jsonPath("$.pendingInvitationCount").value(1));
        members(tripId, otherBearer)
                .andExpect(jsonPath("$.items[1].me").value(true))
                .andExpect(jsonPath("$.pendingInvitationCount").isEmpty());
    }

    /** 같은 여행에서 닉네임과 가린 아이디가 함께 겹치면 구분될 때까지 더 보여 준다. 나간 사람의 지출도 함께 본다. */
    @Test
    void sameNicknamesInOneTripAreToldApartEverywhere() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        long tripId = insertTrip(userId, today(), today());
        long left = insertUser();
        insertMember(tripId, otherUserId);
        jdbcTemplate.update("UPDATE users SET nickname = '같은이름', login_id = ? WHERE id = ?", "same" + suffix + "a", userId);
        jdbcTemplate.update("UPDATE users SET nickname = '같은이름', login_id = ? WHERE id = ?",
                "same" + suffix + "b", otherUserId);
        jdbcTemplate.update("UPDATE users SET nickname = '같은이름', login_id = ? WHERE id = ?", "same" + suffix + "c", left);
        long byLeft = insertExpense(tripId, null, "food", 1, today());
        long byMember = insertExpense(tripId, null, "food", 2, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                left, byLeft);
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                otherUserId, byMember);
        long receipt = insertReceipt(otherUserId, tripId, "REVIEW_REQUIRED");
        String owner = "same" + suffix + "a***";
        String member = "same" + suffix + "b***";
        String leftMask = "same" + suffix + "c***";

        members(tripId, otherBearer)
                .andExpect(jsonPath("$.items[0].loginIdMasked").value(owner))
                .andExpect(jsonPath("$.items[1].loginIdMasked").value(member));
        trip(tripId, otherBearer).andExpect(jsonPath("$.owner.loginIdMasked").value(owner));
        expense(tripId, byLeft).andExpect(jsonPath("$.recordedBy.loginIdMasked").value(leftMask));
        expense(tripId, byMember).andExpect(jsonPath("$.recordedBy.loginIdMasked").value(member));
        receipt(tripId, receipt, bearer).andExpect(jsonPath("$.uploadedBy.loginIdMasked").value(member));

        // 다른 여행에서는 겹치는 사람이 없으니 기본 규칙이다.
        long solo = insertTrip(userId, today(), today());
        trip(solo, bearer).andExpect(jsonPath("$.owner.loginIdMasked").value("sa***"));
    }

    /** 나가면 지출, 장소, 확정한 영수증은 남고 그 여행의 내 알림, 대화, 확정 안 한 영수증만 지워진다. */
    @Test
    void leavingKeepsSharedRecordsAndRemovesOnlyMyRowsOfThatTrip() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long otherTrip = insertTrip(otherUserId, today(), today());
        insertMember(tripId, otherUserId);
        long place = insertPlace(tripId, "kept-" + UUID.randomUUID(), null);
        long expense = insertExpense(tripId, place, "food", 1, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                otherUserId, expense);
        long confirmed = insertReceipt(otherUserId, tripId, "REVIEW_REQUIRED");
        jdbcTemplate.update("UPDATE receipts SET status = 'CONFIRMED', expense_id = ? WHERE id = ?", expense, confirmed);
        long open = insertReceipt(otherUserId, tripId, "REVIEW_REQUIRED");
        String openKey = jdbcTemplate.queryForObject("SELECT storage_key FROM receipts WHERE id = ?", String.class, open);
        long ownersOpen = insertReceipt(userId, tripId, "REVIEW_REQUIRED");
        insertNotification(otherUserId, tripId);
        insertNotification(otherUserId, otherTrip);
        insertNotification(userId, tripId);
        insertConversation(otherUserId, tripId);
        insertConversation(otherUserId, otherTrip);
        insertConversation(userId, tripId);

        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/members/me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());

        assertEquals(List.of(expense), ids("SELECT id FROM expenses WHERE trip_id = ? AND deleted_at IS NULL", tripId));
        assertEquals(List.of(place), ids("SELECT id FROM trip_places WHERE trip_id = ?", tripId));
        assertEquals(List.of(confirmed, ownersOpen), ids("SELECT id FROM receipts WHERE trip_id = ? ORDER BY id", tripId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM receipt_image_deletions WHERE storage_key = ?", Long.class, openKey));
        assertEquals(List.of(otherTrip), ids("SELECT trip_id FROM notifications WHERE user_id = ?", otherUserId));
        assertEquals(List.of(tripId), ids("SELECT trip_id FROM notifications WHERE user_id = ?", userId));
        assertEquals(List.of(otherTrip), ids("SELECT trip_id FROM chat_conversations WHERE user_id = ?", otherUserId));
        assertEquals(List.of(tripId), ids("SELECT trip_id FROM chat_conversations WHERE user_id = ?", userId));
        assertTrue(ids("SELECT user_id FROM trip_members WHERE trip_id = ?", tripId).isEmpty());

        trip(tripId, otherBearer).andExpect(status().isNotFound());
        expense(tripId, expense).andExpect(jsonPath("$.recordedBy.state").value("USER"))
                .andExpect(jsonPath("$.recordedBy.userId").value(Long.toString(otherUserId)));
        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/members/me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
    }

    @Test
    void ownerCannotLeaveAndOnlyOwnerRemovesMembers() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(2), today().minusDays(1));
        long third = insertUser();
        insertMember(tripId, otherUserId);
        insertMember(tripId, third);
        String path = "/api/v1/trips/" + tripId + "/members/";

        problem(delete(path + "me"), bearer, 409, "OWNER_CANNOT_LEAVE");
        problem(delete(path + userId), bearer, 409, "OWNER_CANNOT_LEAVE");
        problem(delete(path + third), otherBearer, 403, "TRIP_PERMISSION_DENIED");
        problem(delete(path + insertUser()), bearer, 404, "RESOURCE_NOT_FOUND");

        // 완료한 여행에서도 내보내기와 나가기가 된다.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/trips/" + tripId + "/complete").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        mockMvc.perform(delete(path + third).header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isNoContent());
        problem(delete(path + third), bearer, 404, "RESOURCE_NOT_FOUND");
        mockMvc.perform(delete(path + "me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        members(tripId, bearer).andExpect(jsonPath("$.items.length()").value(1));
        trip(tripId, bearer).andExpect(jsonPath("$.memberCount").value(1));
    }

    /** 같은 멤버를 나가기와 내보내기가 동시에 지우면 하나만 성공한다(여행 행을 먼저 잠근다). */
    @Test
    void concurrentLeaveAndRemoveOfSameMemberSucceedOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            long tripId = insertTrip(userId, today(), today());
            insertMember(tripId, otherUserId);
            String path = "/api/v1/trips/" + tripId + "/members/";
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<Integer> leave = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mockMvc.perform(delete(path + "me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> remove = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mockMvc.perform(delete(path + otherUserId).header(HttpHeaders.AUTHORIZATION, bearer))
                        .andReturn().getResponse().getStatus();
            };
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                var results = executor.invokeAll(List.of(leave, remove));
                Set<Integer> statuses = Set.of(results.get(0).get(), results.get(1).get());
                assertEquals(Set.of(204, 404), statuses);
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private ResultActions trip(long tripId, String auth) throws Exception {
        return mockMvc.perform(get("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, auth));
    }

    private ResultActions expense(long tripId, long expenseId) throws Exception {
        return mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses/" + expenseId)
                .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());
    }

    private ResultActions receipt(long tripId, long receiptId, String auth) throws Exception {
        return mockMvc.perform(get("/api/v1/trips/" + tripId + "/receipts/" + receiptId)
                .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk());
    }

    private ResultActions members(long tripId, String auth) throws Exception {
        return mockMvc.perform(get("/api/v1/trips/" + tripId + "/members").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk());
    }

    /** 꺼져 있으면 새로 초대하고 참여하는 길만 503이다. 이미 받은 초대를 보고 거절하고 취소하는 길은 열어 둔다. */
    @Test
    void invitingAndJoiningAreUnavailableWhileOffButCleanupStillWorks() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String trip = "/api/v1/trips/" + tripId;
        String key = UUID.randomUUID().toString();
        String lookup = "{\"loginId\":\"someone\"}";
        String token = "{\"token\":\"" + "a".repeat(43) + "\"}";
        unavailable(post(trip + "/invitee-lookup").contentType(MediaType.APPLICATION_JSON).content(lookup), bearer);
        unavailable(post(trip + "/invitations").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(lookup), bearer);
        unavailable(post(trip + "/invitation-links").header("Idempotency-Key", key), bearer);
        unavailable(post("/api/v1/invitation-links/preview").contentType(MediaType.APPLICATION_JSON).content(token), null);
        unavailable(post("/api/v1/invitation-links/accept").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(token), otherBearer);

        long kept = insertUserInvitation(tripId, otherUserId);
        long cancelled = insertUserInvitation(insertTrip(userId, today(), today()), otherUserId);
        unavailable(post("/api/v1/invitations/" + kept + "/accept").header("Idempotency-Key", key), otherBearer);
        mockMvc.perform(get("/api/v1/invitations/received").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        mockMvc.perform(get("/api/v1/invitations/" + kept).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        mockMvc.perform(get(trip + "/invitations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        mockMvc.perform(post("/api/v1/invitations/" + kept + "/decline").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/trips/" + jdbcTemplate.queryForObject(
                        "SELECT trip_id FROM trip_invitations WHERE id = ?", Long.class, cancelled)
                        + "/invitations/" + cancelled).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        assertEquals(List.of("DECLINED", "CANCELLED"), jdbcTemplate.queryForList(
                "SELECT status FROM trip_invitations WHERE id IN (?, ?) ORDER BY id", String.class, kept, cancelled));
    }

    private void unavailable(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String auth)
            throws Exception {
        if (auth != null) {
            request.header(HttpHeaders.AUTHORIZATION, auth);
        }
        mockMvc.perform(request)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("TRIP_SHARING_UNAVAILABLE"));
    }

    private long insertUserInvitation(long tripId, long invitee) {
        jdbcTemplate.update(
                """
                INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, invitee_user_id,
                                              pending_invitee_user_id, status, expires_at, created_at)
                VALUES (?, ?, 'USER', ?, ?, 'PENDING', ?, ?)
                """, tripId, userId, invitee, invitee, Timestamp.from(Instant.now().plusSeconds(3600)),
                Timestamp.from(Instant.now()));
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM trip_invitations WHERE trip_id = ?", Long.class, tripId);
    }

    private void problem(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            String auth, int status, String code) throws Exception {
        mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code));
    }

    private List<Long> ids(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, Long.class, args);
    }

    private long insertReceipt(long uploaderId, long tripId, String status) {
        String key = "it-share/" + UUID.randomUUID() + ".png";
        jdbcTemplate.update(
                """
                INSERT INTO receipts
                    (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status, merchant_name,
                     transaction_date, currency, total_amount, uploaded_at, image_expires_at)
                VALUES (?, ?, ?, 'image/png', 10, UNHEX(SHA2(?, 256)), ?, 'it', ?, 'KRW', 1000, ?, ?)
                """,
                uploaderId, tripId, key, key, status, java.sql.Date.valueOf(today()), Timestamp.from(Instant.now()),
                Timestamp.from(Instant.now().plusSeconds(3600)));
        return jdbcTemplate.queryForObject("SELECT id FROM receipts WHERE storage_key = ?", Long.class, key);
    }

    private void insertNotification(long recipient, long tripId) {
        jdbcTemplate.update(
                """
                INSERT INTO notifications (user_id, trip_id, type, dedupe_key, title, body, payload, created_at)
                VALUES (?, ?, 'DAILY_REPORT', ?, 't', 'b', '{}', NOW(3))
                """, recipient, tripId, "it:" + UUID.randomUUID());
    }

    private void insertConversation(long owner, long tripId) {
        jdbcTemplate.update("INSERT INTO chat_conversations (user_id, trip_id, scope_trip_id, title, created_at,"
                + " last_message_at) VALUES (?, ?, ?, 'it', NOW(3), NOW(3))", owner, tripId, tripId);
    }

    private void insertInvitation(long tripId, Instant expiresAt) {
        jdbcTemplate.update(
                "INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, token_hash, status, expires_at,"
                        + " created_at) VALUES (?, ?, 'LINK', UNHEX(SHA2(?, 256)), 'PENDING', ?, ?)",
                tripId, userId, UUID.randomUUID().toString(), Timestamp.from(expiresAt), Timestamp.from(Instant.now()));
    }
}
