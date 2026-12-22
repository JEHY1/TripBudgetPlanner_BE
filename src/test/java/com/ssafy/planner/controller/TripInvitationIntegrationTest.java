package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ssafy.planner.repository.NotificationDeliveryRepository;
import com.ssafy.planner.repository.TripInvitationRepository;
import com.ssafy.planner.security.SecretDigests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

/** 앱 초대와 링크 초대(결정 D48). 기본 설정(켜짐)으로 시험한다. userId가 만든 사람, otherUserId가 초대받는 사람이다. */
@ExtendWith(OutputCaptureExtension.class)
class TripInvitationIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private SecretDigests digests;

    @Autowired
    private NotificationDeliveryRepository deliveries;

    @MockitoSpyBean
    private TripInvitationRepository invitations;

    @Autowired
    private PasswordEncoder passwordEncoder;

    /** 설정을 따로 두지 않은 기본 설정에서 켜져 있다(TRIP_SHARING_ENABLED가 없으면 켜짐). 이 클래스는 기본 설정으로 돈다. */
    @Test
    void sharingIsOnByDefault() throws Exception {
        mockMvc.perform(get("/api/v1/trip-sharing").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.maxMembers").value(8))
                .andExpect(jsonPath("$.invitationValidDays").value(7));
    }

    @Test
    void lookupFindsExactLoginIdAndShowsOnlyNickname() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long member = insertUser();
        long invited = insertUser();
        insertMember(tripId, member);
        invite(tripId, bearer, loginId(invited)).andExpect(status().isCreated());

        lookup(tripId, bearer, loginId(otherUserId).toUpperCase())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INVITABLE"))
                .andExpect(jsonPath("$.nickname").value("it"))
                .andExpect(jsonPath("$.loginId").value(loginId(otherUserId)))
                .andExpect(jsonPath("$.userId").doesNotExist());
        lookup(tripId, bearer, loginId(userId)).andExpect(jsonPath("$.status").value("SELF"));
        lookup(tripId, bearer, loginId(member)).andExpect(jsonPath("$.status").value("ALREADY_MEMBER"));
        lookup(tripId, bearer, loginId(invited)).andExpect(jsonPath("$.status").value("ALREADY_INVITED"));
        lookup(tripId, bearer, loginId(otherUserId).substring(0, 10))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        lookup(tripId, bearerFor(member), loginId(otherUserId))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TRIP_PERMISSION_DENIED"));
        lookup(tripId, otherBearer, loginId(member)).andExpect(status().isNotFound());
    }

    @Test
    void lookupIsLimitedTwentyTimesInTenMinutesCountingMisses() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        for (int i = 0; i < 20; i++) {
            lookup(tripId, bearer, "no-such-" + UUID.randomUUID()).andExpect(status().isNotFound());
        }
        lookup(tripId, bearer, loginId(otherUserId))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        // 하루 한도는 따로 센다.
        long other = insertTrip(otherUserId, today(), today());
        fillBucket("trip-sharing.lookup.day:user", otherUserId, 100);
        lookup(other, otherBearer, loginId(userId)).andExpect(status().isTooManyRequests());
    }

    /** 초대받은 사람은 수락 전에는 여행 내용(금액, 지출)을 볼 수 없다. 알림에도 이름과 기간만 있다. */
    @Test
    void appInvitationFlowKeepsTripPrivateUntilAccepted() throws Exception {
        long tripId = insertTrip(userId, today(), today(), 777_777L);
        insertExpense(tripId, null, "food", 123_456, today());
        jdbcTemplate.update("UPDATE users SET nickname = '지수' WHERE id = ?", userId);
        String key = UUID.randomUUID().toString();
        String created = invite(tripId, bearer, loginId(otherUserId), key)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.channel").value("USER"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.invitee.nickname").value("it"))
                .andExpect(jsonPath("$.token").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String invitationId = JsonPath.read(created, "$.id");
        assertEquals(created, invite(tripId, bearer, loginId(otherUserId), key).andReturn().getResponse()
                .getContentAsString(), "same key replays");

        String payload = jdbcTemplate.queryForObject(
                "SELECT payload FROM notifications WHERE user_id = ? AND type = 'TRIP_INVITATION'", String.class,
                otherUserId);
        assertEquals(invitationId, JsonPath.read(payload, "$.invitationId"));
        assertEquals("지수", JsonPath.read(payload, "$.inviterNickname"));
        String allOfIt = payload + mockMvc.perform(get("/api/v1/notifications").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andReturn().getResponse().getContentAsString()
                + mockMvc.perform(get("/api/v1/invitations/received").header(HttpHeaders.AUTHORIZATION, otherBearer))
                        .andExpect(jsonPath("$.items[0].id").value(invitationId))
                        .andExpect(jsonPath("$.items[0].inviter.nickname").value("지수"))
                        .andReturn().getResponse().getContentAsString();
        assertFalse(allOfIt.contains("777777") || allOfIt.contains("123456"), allOfIt);
        mockMvc.perform(get("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/invitations/" + invitationId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());

        accept(invitationId, otherBearer)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tripId").value(Long.toString(tripId)))
                .andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.trip.myRole").value("EDITOR"))
                .andExpect(jsonPath("$.trip.memberCount").value(2));
        accept(invitationId, otherBearer).andExpect(jsonPath("$.alreadyMember").value(true));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/invitations/" + invitationId).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        invite(tripId, bearer, loginId(otherUserId)).andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/invitations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items.length()").value(0));

        // 나간 사람이 같은 초대를 다시 수락하면 참여하지 않는다.
        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/members/me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        accept(invitationId, otherBearer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
    }

    @Test
    void invitationErrors() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long member = insertUser();
        insertMember(tripId, member);
        invite(tripId, bearer, loginId(userId)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CANNOT_INVITE_SELF"));
        invite(tripId, bearer, "no-such-" + UUID.randomUUID()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        invite(tripId, bearer, loginId(member)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
        String id = JsonPath.read(invite(tripId, bearer, loginId(otherUserId)).andReturn().getResponse()
                .getContentAsString(), "$.id");
        invite(tripId, bearer, loginId(otherUserId)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_ALREADY_PENDING"))
                .andExpect(jsonPath("$.invitationId").value(id));
        invite(tripId, bearerFor(member), loginId(insertUser())).andExpect(status().isForbidden());
        createLink(tripId, bearerFor(member)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/invitations").header(HttpHeaders.AUTHORIZATION, bearerFor(member)))
                .andExpect(status().isForbidden());

        // 기간이 지난 초대는 대기 자리를 차지하지 않고 같은 사람에게 다시 보낼 수 있다.
        jdbcTemplate.update("UPDATE trip_invitations SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), Long.parseLong(id));
        invite(tripId, bearer, loginId(otherUserId)).andExpect(status().isCreated());

        fillBucket("trip-sharing.invite.day:user", userId, 30);
        createLink(tripId, bearer).andExpect(status().isTooManyRequests());
    }

    /** 만든 사람 + 멤버 + 대기 중 초대가 8명을 넘지 않는다. */
    @Test
    void memberLimitCountsPendingInvitations() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        insertMember(tripId, insertUser());
        for (int i = 0; i < 5; i++) {
            createLink(tripId, bearer).andExpect(status().isCreated());
        }
        invite(tripId, bearer, loginId(otherUserId)).andExpect(status().isCreated());
        createLink(tripId, bearer).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TRIP_MEMBER_LIMIT"));
        invite(tripId, bearer, loginId(insertUser())).andExpect(jsonPath("$.code").value("TRIP_MEMBER_LIMIT"));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/members").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.pendingInvitationCount").value(6));
    }

    @Test
    void declineCancelAndExpiry() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String declined = invitationId(invite(tripId, bearer, loginId(otherUserId)));
        mockMvc.perform(post("/api/v1/invitations/" + declined + "/decline").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/invitations/" + declined + "/decline").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        accept(declined, otherBearer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
        cancel(tripId, declined).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));

        String cancelled = invitationId(invite(tripId, bearer, loginId(otherUserId)));
        cancel(tripId, cancelled).andExpect(status().isNoContent());
        cancel(tripId, cancelled).andExpect(status().isNoContent());
        accept(cancelled, otherBearer).andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("INVITATION_CANCELLED"));
        mockMvc.perform(get("/api/v1/invitations/" + cancelled).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        String expired = invitationId(invite(tripId, bearer, loginId(otherUserId)));
        jdbcTemplate.update("UPDATE trip_invitations SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), Long.parseLong(expired));
        mockMvc.perform(get("/api/v1/invitations/received").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.items.length()").value(0));
        accept(expired, otherBearer).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("INVITATION_EXPIRED"));
        cancel(tripId, expired).andExpect(status().isNoContent());

        // 여행이 지워지면 초대는 취소로 보이고 수락할 수 없다.
        String orphan = invitationId(invite(tripId, bearer, loginId(otherUserId)));
        mockMvc.perform(delete("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer)
                .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/invitations/" + orphan).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.trip").doesNotExist());
        accept(orphan, otherBearer).andExpect(status().isGone());
    }

    /** 링크 토큰은 응답에만 있고 DB, 멱등 저장소, 로그에 원문이 남지 않는다. 한 사람만 쓸 수 있다. */
    @Test
    void linkIsSingleUseAndTokenIsNeverStoredInPlain(CapturedOutput output) throws Exception {
        long tripId = insertTrip(userId, today(), today(), 777_777L);
        jdbcTemplate.update("UPDATE users SET nickname = '지수' WHERE id = ?", userId);
        String key = UUID.randomUUID().toString();
        String body = createLink(tripId, bearer, key).andExpect(status().isCreated())
                .andExpect(jsonPath("$.channel").value("LINK"))
                .andExpect(jsonPath("$.invitee").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.token");
        assertEquals(43, token.length());
        assertEquals(body, createLink(tripId, bearer, key).andReturn().getResponse().getContentAsString());
        long id = Long.parseLong(JsonPath.read(body, "$.id"));
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)),
                jdbcTemplate.queryForObject("SELECT token_hash FROM trip_invitations WHERE id = ?", byte[].class, id));
        for (byte[] stored : jdbcTemplate.queryForList(
                "SELECT response_envelope_encrypted FROM idempotency_operations WHERE user_id = ?", byte[].class, userId)) {
            assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains(token));
        }
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/invitations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items[0].token").doesNotExist());

        String preview = preview(token).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.inviter.nickname").value("지수"))
                .andExpect(jsonPath("$.trip.startDate").value(today().toString()))
                .andReturn().getResponse().getContentAsString();
        assertFalse(preview.contains("777777") || preview.contains("budget"), preview);
        preview("no-such-token").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITATION_NOT_FOUND"));

        // 만든 사람이 열면 링크는 쓰지 않는다.
        acceptLink(token, bearer).andExpect(jsonPath("$.alreadyMember").value(true));
        acceptLink(token, otherBearer).andExpect(status().isOk()).andExpect(jsonPath("$.alreadyMember").value(false))
                .andExpect(jsonPath("$.trip.myRole").value("EDITOR"));
        // 이미 쓴 사람이 다시 열면(지금도 멤버) 200, 다른 사람은 409.
        acceptLink(token, otherBearer).andExpect(status().isOk()).andExpect(jsonPath("$.alreadyMember").value(true));
        String third = bearerFor(insertUser());
        acceptLink(token, third).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITATION_ALREADY_USED"));
        preview(token).andExpect(jsonPath("$.status").value("ACCEPTED")).andExpect(jsonPath("$.trip").doesNotExist())
                .andExpect(jsonPath("$.inviter").doesNotExist());
        // 나간 사람은 같은 링크로 다시 참여할 수 없다.
        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/members/me").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNoContent());
        acceptLink(token, otherBearer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_ALREADY_USED"));
        acceptLink("no-such-token", third).andExpect(status().isNotFound());

        assertFalse(output.getAll().contains(token), "token must not be logged");
    }

    @Test
    void sameLinkAcceptedAtOnceLetsOnlyOnePersonIn() throws Exception {
        for (int round = 0; round < 3; round++) {
            long tripId = insertTrip(userId, today(), today());
            String token = JsonPath.read(createLink(tripId, bearer).andReturn().getResponse().getContentAsString(), "$.token");
            List<String> people = List.of(bearerFor(insertUser()), bearerFor(insertUser()), bearerFor(insertUser()));
            List<Integer> statuses = together(people.stream()
                    .map(auth -> (Callable<Integer>) () -> acceptLink(token, auth).andReturn().getResponse().getStatus())
                    .toList());
            assertEquals(List.of(200, 409, 409), statuses.stream().sorted().toList());
            assertEquals(1L, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM trip_members WHERE trip_id = ?", Long.class, tripId));
        }
    }

    /** 자리가 하나 남았을 때 두 초대를 동시에 수락하면 한 명만 들어간다(여행 행을 먼저 잠그고 센다). */
    @Test
    void concurrentAcceptsNeverExceedTheLimit() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        for (int i = 0; i < 6; i++) {
            insertMember(tripId, insertUser());
        }
        List<String> ids = new ArrayList<>();
        List<String> people = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            long invitee = insertUser();
            jdbcTemplate.update(
                    """
                    INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, invitee_user_id,
                                                  pending_invitee_user_id, status, expires_at, created_at)
                    VALUES (?, ?, 'USER', ?, ?, 'PENDING', ?, ?)
                    """, tripId, userId, invitee, invitee, Timestamp.from(Instant.now().plusSeconds(3600)),
                    Timestamp.from(Instant.now()));
            ids.add(Long.toString(jdbcTemplate.queryForObject(
                    "SELECT id FROM trip_invitations WHERE invitee_user_id = ?", Long.class, invitee)));
            people.add(bearerFor(invitee));
        }
        List<Integer> statuses = together(List.of(
                () -> accept(ids.get(0), people.get(0)).andReturn().getResponse().getStatus(),
                () -> accept(ids.get(1), people.get(1)).andReturn().getResponse().getStatus()));
        assertEquals(List.of(200, 409), statuses.stream().sorted().toList());
        assertEquals(7L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_members WHERE trip_id = ?", Long.class, tripId));
    }

    /** 자리가 하나 남았을 때 초대 두 개를 동시에 만들면 하나만 만들어진다. */
    @Test
    void concurrentInvitationsNeverExceedTheLimit() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        for (int i = 0; i < 6; i++) {
            insertMember(tripId, insertUser());
        }
        String first = loginId(insertUser());
        List<Integer> statuses = together(List.of(
                () -> createLink(tripId, bearer).andReturn().getResponse().getStatus(),
                () -> invite(tripId, bearer, first).andReturn().getResponse().getStatus()));
        assertEquals(List.of(201, 409), statuses.stream().sorted().toList());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_invitations WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId));
    }

    /** 만든 사람이 탈퇴하는 순간 수락하면, 먼저 참여한 멤버가 넘겨받고 수락한 사람은 들어오거나 취소를 받는다. */
    @Test
    void acceptRacingOwnerWithdrawalKeepsOwnershipConsistent() throws Exception {
        for (int round = 0; round < 3; round++) {
            long owner = insertUser();
            jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", passwordEncoder.encode("pw-for-it"), owner);
            long tripId = insertTrip(owner, today(), today());
            long earliest = insertUser();
            insertMember(tripId, earliest);
            long invitee = insertUser();
            String id = invitationId(invite(tripId, bearerFor(owner), loginId(invitee)));
            List<Integer> statuses = together(List.of(
                    () -> mockMvc.perform(post("/api/v1/users/me/withdrawal")
                            .header(HttpHeaders.AUTHORIZATION, bearerFor(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"pw-for-it\"}")).andReturn().getResponse().getStatus(),
                    () -> accept(id, bearerFor(invitee)).andReturn().getResponse().getStatus()));
            assertEquals(204, statuses.get(0));
            assertTrue(Set.of(200, 404, 410).contains(statuses.get(1)), statuses.toString());
            assertEquals(earliest, jdbcTemplate.queryForObject("SELECT user_id FROM trips WHERE id = ?", Long.class, tripId));
            List<Long> members = jdbcTemplate.queryForList(
                    "SELECT user_id FROM trip_members WHERE trip_id = ?", Long.class, tripId);
            assertEquals(statuses.get(1) == 200 ? List.of(invitee) : List.of(), members);
        }
    }

    @Test
    void previewIsLimitedPerAddressAndLinkAcceptPerUser() throws Exception {
        String address = "198.51.100." + (int) (Math.random() * 200 + 1);
        for (int i = 0; i < 30; i++) {
            preview("no-such-" + i, address).andExpect(status().isNotFound());
        }
        preview("no-such-token", address).andExpect(status().isTooManyRequests());
        fillBucket("trip-sharing.link-accept.10m:user", otherUserId, 30);
        acceptLink("no-such-token", otherBearer).andExpect(status().isTooManyRequests());
        jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?",
                (Object) digests.rateLimitScopeHash("trip-sharing.preview.10m:address", address));
    }

    @Test
    void invitationPushTargetCarriesInvitationId() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String id = invitationId(invite(tripId, bearer, loginId(otherUserId)));
        long notificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM notifications WHERE user_id = ? AND type = 'TRIP_INVITATION'", Long.class, otherUserId);
        jdbcTemplate.update("INSERT INTO notification_deliveries (notification_id, status, created_at, updated_at)"
                + " VALUES (?, 'PENDING', NOW(3), NOW(3))", notificationId);
        long deliveryId = jdbcTemplate.queryForObject(
                "SELECT id FROM notification_deliveries WHERE notification_id = ?", Long.class, notificationId);
        assertEquals(id, deliveries.findTarget(deliveryId).orElseThrow().invitationId());
    }

    /** 여행 아래 초대 엔드포인트의 역할별 표: 만든 사람만 되고, 멤버는 403, 남은 404. */
    @Test
    void invitationEndpointsAreOwnerOnly() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        long member = insertUser();
        insertMember(tripId, member);
        String stranger = bearerFor(insertUser());
        String target = loginId(insertUser());
        String pending = invitationId(createLink(tripId, bearer));
        List<Call> calls = List.of(
                auth -> lookup(tripId, auth, target),
                auth -> invite(tripId, auth, target),
                auth -> createLink(tripId, auth),
                auth -> mockMvc.perform(get("/api/v1/trips/" + tripId + "/invitations")
                        .header(HttpHeaders.AUTHORIZATION, auth)),
                auth -> mockMvc.perform(delete("/api/v1/trips/" + tripId + "/invitations/" + pending)
                        .header(HttpHeaders.AUTHORIZATION, auth)));
        for (Call call : calls) {
            call.apply(stranger).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
            call.apply(bearerFor(member)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("TRIP_PERMISSION_DENIED"));
            int owner = call.apply(bearer).andReturn().getResponse().getStatus();
            assertTrue(owner >= 200 && owner < 300, "owner got " + owner);
        }
    }

    /** 교착으로 실패한 시도는 트랜잭션 전체가 롤백되고 처음부터 다시 한다. 알림, 초대, 횟수가 두 번 남지 않는다. */
    @Test
    void aLockConflictRetriesTheWholeInvitationWithoutDuplicates() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        // 초대 행과 알림을 만든 뒤(트랜잭션의 끝 무렵) 한 번 교착한다.
        doThrow(new CannotAcquireLockException("test deadlock")).doCallRealMethod()
                .when(invitations).find(anyLong(), eq(false));
        invite(tripId, bearer, loginId(otherUserId)).andExpect(status().isCreated());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'TRIP_INVITATION'", Long.class,
                otherUserId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_invitations WHERE trip_id = ?", Long.class, tripId));
        assertEquals(1, bucket("trip-sharing.invite.day:user", userId));

        // 계속 교착하면 정해진 횟수 뒤 500이고 아무것도 남지 않는다. 같은 키로 다시 보내면 처리된다.
        long other = insertUser();
        String key = UUID.randomUUID().toString();
        clearInvocations(invitations);
        doThrow(new CannotAcquireLockException("test deadlock")).when(invitations).find(anyLong(), eq(false));
        invite(tripId, bearer, loginId(other), key).andExpect(status().isInternalServerError());
        verify(invitations, times(3)).find(anyLong(), eq(false));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ?", Long.class, other));
        assertEquals(1, bucket("trip-sharing.invite.day:user", userId));
        doCallRealMethod().when(invitations).find(anyLong(), eq(false));
        invite(tripId, bearer, loginId(other), key).andExpect(status().isCreated());
        assertEquals(2, bucket("trip-sharing.invite.day:user", userId));
    }

    /** 같은 키의 재전송은 저장된 응답을 주고 한도를 쓰지 않는다. 429는 저장하지 않아 같은 키로 나중에 다시 보낼 수 있다. */
    @Test
    void replaysDoNotUseTheLimitAndRateLimitedKeysCanBeSentAgain() throws Exception {
        long tripId = insertTrip(userId, today(), today());
        String key = UUID.randomUUID().toString();
        invite(tripId, bearer, loginId(otherUserId), key).andExpect(status().isCreated());
        fillBucket("trip-sharing.invite.day:user", userId, 30);
        invite(tripId, bearer, loginId(otherUserId), key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"));

        String limited = UUID.randomUUID().toString();
        createLink(tripId, bearer, limited).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        assertEquals(30, bucket("trip-sharing.invite.day:user", userId));
        jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?",
                (Object) digests.rateLimitScopeHash("trip-sharing.invite.day:user", Long.toString(userId)));
        createLink(tripId, bearer, limited).andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotency-Replayed"));
    }

    // ---- 도움 ----

    private int bucket(String scope, long id) {
        return jdbcTemplate.queryForObject("SELECT attempts FROM auth_login_rate_limits WHERE scope_hash = ?",
                Integer.class, (Object) digests.rateLimitScopeHash(scope, Long.toString(id)));
    }

    private String loginId(long id) {
        return jdbcTemplate.queryForObject("SELECT login_id FROM users WHERE id = ?", String.class, id);
    }

    private void fillBucket(String scope, long id, int attempts) {
        jdbcTemplate.update(
                "INSERT INTO auth_login_rate_limits (scope_hash, attempts, window_started_at, updated_at)"
                        + " VALUES (?, ?, NOW(3), NOW(3)) ON DUPLICATE KEY UPDATE attempts = VALUES(attempts),"
                        + " window_started_at = NOW(3)",
                digests.rateLimitScopeHash(scope, Long.toString(id)), attempts);
    }

    private ResultActions lookup(long tripId, String auth, String loginId) throws Exception {
        return mockMvc.perform(post("/api/v1/trips/" + tripId + "/invitee-lookup")
                .header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + loginId + "\"}"));
    }

    private ResultActions invite(long tripId, String auth, String loginId) throws Exception {
        return invite(tripId, auth, loginId, UUID.randomUUID().toString());
    }

    private ResultActions invite(long tripId, String auth, String loginId, String key) throws Exception {
        return mockMvc.perform(post("/api/v1/trips/" + tripId + "/invitations")
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + loginId + "\"}"));
    }

    private ResultActions createLink(long tripId, String auth) throws Exception {
        return createLink(tripId, auth, UUID.randomUUID().toString());
    }

    private ResultActions createLink(long tripId, String auth, String key) throws Exception {
        return mockMvc.perform(post("/api/v1/trips/" + tripId + "/invitation-links")
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", key));
    }

    private ResultActions cancel(long tripId, String invitationId) throws Exception {
        return mockMvc.perform(delete("/api/v1/trips/" + tripId + "/invitations/" + invitationId)
                .header(HttpHeaders.AUTHORIZATION, bearer));
    }

    private ResultActions accept(String invitationId, String auth) throws Exception {
        return mockMvc.perform(post("/api/v1/invitations/" + invitationId + "/accept")
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", UUID.randomUUID().toString()));
    }

    private ResultActions preview(String token) throws Exception {
        return preview(token, "203.0.113." + (int) (Math.random() * 200 + 1));
    }

    private ResultActions preview(String token, String address) throws Exception {
        return mockMvc.perform(post("/api/v1/invitation-links/preview")
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"));
    }

    private ResultActions acceptLink(String token, String auth) throws Exception {
        return mockMvc.perform(post("/api/v1/invitation-links/accept")
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"));
    }

    private static String invitationId(ResultActions actions) throws Exception {
        return JsonPath.read(actions.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private static List<Integer> together(List<Callable<Integer>> tasks) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> task : tasks) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private interface Call {
        ResultActions apply(String auth) throws Exception;
    }
}
