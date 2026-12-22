package com.ssafy.planner.service;

import com.ssafy.planner.config.TripSharingProperties;
import com.ssafy.planner.dto.InvitationAcceptResponse;
import com.ssafy.planner.dto.InvitationListResponse;
import com.ssafy.planner.dto.InvitationResponse;
import com.ssafy.planner.dto.InvitationTokenRequest;
import com.ssafy.planner.dto.InviteeLoginIdRequest;
import com.ssafy.planner.dto.InviteeLookupResponse;
import com.ssafy.planner.dto.LinkPreviewResponse;
import com.ssafy.planner.dto.PersonResponse;
import com.ssafy.planner.dto.ReceivedInvitationListResponse;
import com.ssafy.planner.dto.ReceivedInvitationResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.repository.NotificationRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripInvitationRepository;
import com.ssafy.planner.repository.TripInvitationRepository.Invitation;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.repository.TripSharingRepository;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 앱 초대와 링크 초대(결정 D48).
 * <ul>
 *   <li>멤버 수를 바꾸거나 세는 작업은 모두 여행 행을 먼저 잠그고 그 안에서 센다. 만든 사람, 멤버, 대기 중 초대를 합쳐
 *       {@code maxMembers}를 넘지 않는다. 같은 링크를 두 사람이 동시에 수락해도 한 명만 참여한다.</li>
 *   <li>사용자 행이 필요하면(초대받는 사람, 수락하는 사람, 초대한 사람) 여행 행보다 먼저 공유 잠금으로 잡는다. 회원 탈퇴는
 *       사용자 행, 그다음 여행 행 순서로 잠그므로 같은 순서를 지켜 교착하지 않는다.</li>
 *   <li>링크 토큰은 만든 응답에서만 준다. DB에는 SHA-256만 두고, 멱등 재생 응답은 기존 암호화 저장소에 둔다.
 *       로그에 쓰지 않는다.</li>
 *   <li>기능이 꺼져 있으면 아이디 확인, 초대, 링크, 미리보기, 수락은 503이다. 취소, 받은 초대 보기, 거절은 된다.</li>
 *   <li>한 요청은 커넥션을 하나만 쓴다. 멱등 트랜잭션 안에서 별도 트랜잭션(REQUIRES_NEW)을 열면 풀(5개)이 모두
 *       바깥 트랜잭션에 묶인 채 서로 기다려 서버 전체가 멈춘다. 횟수 제한은 같은 트랜잭션에서 센다.</li>
 *   <li>쓰기 트랜잭션은 READ COMMITTED로 열고, 교착하면 트랜잭션 전체를 처음부터 다시 한다({@link LockRetry}).</li>
 * </ul>
 */
@Service
public class TripInvitationService {
    static final String LOOKUP_SHORT_SCOPE = "trip-sharing.lookup.10m:user";
    static final String LOOKUP_DAY_SCOPE = "trip-sharing.lookup.day:user";
    static final String INVITE_DAY_SCOPE = "trip-sharing.invite.day:user";
    static final String PREVIEW_SCOPE = "trip-sharing.preview.10m:address";
    static final String LINK_ACCEPT_SCOPE = "trip-sharing.link-accept.10m:user";
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private static final Duration DAY = Duration.ofDays(1);
    private static final int TOKEN_BYTES = 32;

    private final TripSharingProperties properties;
    private final TripInvitationRepository repository;
    private final TripSharingRepository sharingRepository;
    private final TripRepository tripRepository;
    private final AuthRepository authRepository;
    private final NotificationRepository notificationRepository;
    private final WebPushDispatcher webPushDispatcher;
    private final LoginRateLimiter rateLimiter;
    private final TripIdempotencyStore idempotencyStore;
    private final TripAccess tripAccess;
    private final TripViews tripViews;
    private final ObjectMapper objectMapper;
    /** 멱등 저장소를 쓰지 않는 쓰기(취소, 거절). */
    private final TransactionTemplate writeTransaction;
    /** 아이디 확인과 미리보기의 횟수 세기. 바깥 트랜잭션 없이 혼자 열고 닫는다. */
    private final TransactionTemplate limitTransaction;
    private final TransactionTemplate readTransaction;
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    TripInvitationService(
            TripSharingProperties properties,
            TripInvitationRepository repository,
            TripSharingRepository sharingRepository,
            TripRepository tripRepository,
            AuthRepository authRepository,
            NotificationRepository notificationRepository,
            WebPushDispatcher webPushDispatcher,
            LoginRateLimiter rateLimiter,
            TripIdempotencyStore idempotencyStore,
            TripAccess tripAccess,
            TripViews tripViews,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.sharingRepository = sharingRepository;
        this.tripRepository = tripRepository;
        this.authRepository = authRepository;
        this.notificationRepository = notificationRepository;
        this.webPushDispatcher = webPushDispatcher;
        this.rateLimiter = rateLimiter;
        this.idempotencyStore = idempotencyStore;
        this.tripAccess = tripAccess;
        this.tripViews = tripViews;
        this.objectMapper = objectMapper;
        this.writeTransaction = LockRetry.readCommitted(transactionManager, false);
        this.limitTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction = LockRetry.readCommitted(transactionManager, true);
        this.clock = clock;
    }

    // ---- 만든 사람 ----

    /** 아이디 확인. 정확히 일치만 찾고 닉네임만 준다. 못 찾아도 횟수에 넣는다(10분 20회, 하루 100회). */
    public InviteeLookupResponse lookup(long userId, long tripId, InviteeLoginIdRequest request) {
        requireEnabled();
        readTransaction.executeWithoutResult(status -> tripAccess.require(userId, tripId, TripPermission.OWNER));
        consumeAlone(LOOKUP_SHORT_SCOPE, Long.toString(userId), 20, TEN_MINUTES);
        consumeAlone(LOOKUP_DAY_SCOPE, Long.toString(userId), 100, DAY);
        return readTransaction.execute(status -> {
            TripRecord trip = tripAccess.require(userId, tripId, TripPermission.OWNER);
            UserAccount invitee = findInvitee(request.loginId());
            InviteeLookupResponse.Status result;
            if (invitee.id() == userId) {
                result = InviteeLookupResponse.Status.SELF;
            } else if (invitee.id() == trip.userId() || repository.isMember(tripId, invitee.id())) {
                result = InviteeLookupResponse.Status.ALREADY_MEMBER;
            } else if (repository.findPendingFor(tripId, invitee.id(), clock.instant()).isPresent()) {
                result = InviteeLookupResponse.Status.ALREADY_INVITED;
            } else {
                result = InviteeLookupResponse.Status.INVITABLE;
            }
            return new InviteeLookupResponse(invitee.loginId(), invitee.nickname(), result);
        });
    }

    /** 앱 초대. 상대에게 TRIP_INVITATION 알림을 만든다(설정과 관계없이 인앱, 웹 푸시는 상대가 켰을 때). */
    public ResponseEntity<?> invite(
            long userId, long tripId, String idempotencyKey, InviteeLoginIdRequest request, String requestPath) {
        requireEnabled();
        return idempotent("Inviting", userId, "trip.invitation.create:trip:" + tripId, idempotencyKey, request,
                requestPath, () -> inviteWithinRequest(userId, tripId, request));
    }

    private ResponseEntity<InvitationResponse> inviteWithinRequest(
            long userId, long tripId, InviteeLoginIdRequest request) {
        // 상대가 지금 탈퇴 중이면 여기서 기다리고, 끝나면 없는 사용자로 본다.
        Optional<UserAccount> found = authRepository.findUserByLoginId(request.loginId().trim());
        List<Long> users = new ArrayList<>(List.of(userId));
        found.ifPresent(user -> users.add(user.id()));
        repository.lockUsersShared(users);
        // 사용자 행 다음에 센다. 탈퇴도 사용자 행을 먼저 잠근 뒤 횟수 행을 지운다.
        consumeHere(INVITE_DAY_SCOPE, Long.toString(userId), 30, DAY);
        TripRecord trip = tripAccess.lockOnly(userId, tripId, TripPermission.OWNER);
        UserAccount invitee = found.flatMap(user -> authRepository.findUserById(user.id()))
                .orElseThrow(ApiException::userNotFound);
        if (invitee.id() == userId) {
            throw ApiException.cannotInviteSelf();
        }
        if (invitee.id() == trip.userId() || repository.isMember(tripId, invitee.id())) {
            throw ApiException.alreadyMember();
        }
        Instant now = clock.instant();
        repository.expireStale(tripId, now);
        Optional<Long> pending = repository.findPendingFor(tripId, invitee.id(), now);
        if (pending.isPresent()) {
            throw ApiException.invitationAlreadyPending(Long.toString(pending.get()));
        }
        requireRoomForInvitation(tripId, now);
        Instant expiresAt = now.plus(Duration.ofDays(properties.invitationValidDays()));
        long id = repository.insertUserInvitation(tripId, userId, invitee.id(), expiresAt, now);
        notifyInvitee(id, trip, invitee.id(), now);
        Invitation created = repository.find(id, false).orElseThrow();
        return ResponseEntity.created(URI.create("/api/v1/trips/" + tripId + "/invitations/" + id))
                .body(toSent(created, null));
    }

    /** 링크 초대. 토큰은 이 응답에서만 준다. 한 사람만 쓸 수 있고 7일 뒤 만료된다. */
    public ResponseEntity<?> createLink(long userId, long tripId, String idempotencyKey, String requestPath) {
        requireEnabled();
        return idempotent("Creating an invitation link", userId, "trip.invitation.link:trip:" + tripId,
                idempotencyKey, Map.of(), requestPath, () -> createLinkWithinRequest(userId, tripId));
    }

    private ResponseEntity<InvitationResponse> createLinkWithinRequest(long userId, long tripId) {
        repository.lockUsersShared(List.of(userId));
        consumeHere(INVITE_DAY_SCOPE, Long.toString(userId), 30, DAY);
        tripAccess.lockOnly(userId, tripId, TripPermission.OWNER);
        Instant now = clock.instant();
        repository.expireStale(tripId, now);
        requireRoomForInvitation(tripId, now);
        byte[] raw = new byte[TOKEN_BYTES];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant expiresAt = now.plus(Duration.ofDays(properties.invitationValidDays()));
        long id = repository.insertLinkInvitation(tripId, userId, tokenHash(token), expiresAt, now);
        Invitation created = repository.find(id, false).orElseThrow();
        return ResponseEntity.created(URI.create("/api/v1/trips/" + tripId + "/invitations/" + id))
                .body(toSent(created, token));
    }

    @Transactional(readOnly = true)
    public InvitationListResponse listSent(long userId, long tripId) {
        tripAccess.require(userId, tripId, TripPermission.OWNER);
        return new InvitationListResponse(repository.listPending(tripId, clock.instant()).stream()
                .map(invitation -> toSent(invitation, null))
                .toList());
    }

    /** 대기 중이면 취소. 이미 취소·만료면 그대로 204, 수락·거절했으면 409. 기능이 꺼져 있어도 된다. */
    public void cancel(long userId, long tripId, long invitationId) {
        LockRetry.run("Cancelling an invitation", () -> writeTransaction.executeWithoutResult(
                status -> cancelWithinTransaction(userId, tripId, invitationId)));
    }

    private void cancelWithinTransaction(long userId, long tripId, long invitationId) {
        tripAccess.lockOnly(userId, tripId, TripPermission.OWNER);
        Invitation invitation = repository.find(invitationId, true)
                .filter(row -> row.tripId() == tripId)
                .orElseThrow(ApiException::notFound);
        Instant now = clock.instant();
        switch (invitation.effectiveStatus(now)) {
            case "PENDING" -> repository.close(invitationId, "CANCELLED", now);
            case "EXPIRED" -> repository.close(invitationId, "EXPIRED", now);
            case "CANCELLED" -> { }
            default -> throw ApiException.invitationNotPending();
        }
    }

    // ---- 초대받은 사람 ----

    @Transactional(readOnly = true)
    public ReceivedInvitationListResponse listReceived(long userId) {
        Instant now = clock.instant();
        return new ReceivedInvitationListResponse(repository.listReceived(userId, now).stream()
                .map(invitation -> toReceived(invitation, now))
                .toList());
    }

    /** 내 앱 초대 하나. 남의 초대와 링크 초대는 404. */
    @Transactional(readOnly = true)
    public ReceivedInvitationResponse getReceived(long userId, long invitationId) {
        return toReceived(requireMine(userId, invitationId), clock.instant());
    }

    public ResponseEntity<?> accept(long userId, long invitationId, String idempotencyKey, String requestPath) {
        requireEnabled();
        return idempotent("Accepting an invitation", userId, "trip.invitation.accept:invitation:" + invitationId,
                idempotencyKey, Map.of(), requestPath, () -> {
                    Invitation seen = requireMine(userId, invitationId);
                    return ResponseEntity.ok(join(userId, seen, false));
                });
    }

    /** 거절. 이미 거절·만료·취소면 204, 수락했으면 409. 기능이 꺼져 있어도 된다. */
    public void decline(long userId, long invitationId) {
        LockRetry.run("Declining an invitation", () -> writeTransaction.executeWithoutResult(
                status -> declineWithinTransaction(userId, invitationId)));
    }

    private void declineWithinTransaction(long userId, long invitationId) {
        Invitation seen = requireMine(userId, invitationId);
        tripRepository.lockActiveTripById(seen.tripId());
        Invitation invitation = repository.find(invitationId, true).orElseThrow(ApiException::notFound);
        Instant now = clock.instant();
        switch (invitation.effectiveStatus(now)) {
            case "PENDING" -> repository.close(invitationId, "DECLINED", now);
            case "EXPIRED" -> repository.close(invitationId, "EXPIRED", now);
            case "ACCEPTED" -> throw ApiException.invitationNotPending();
            default -> { }
        }
    }

    // ---- 링크 ----

    /** 로그인 없이 링크의 여행 이름, 기간, 초대한 사람만 본다. IP마다 10분 30회. */
    public LinkPreviewResponse preview(InvitationTokenRequest request, String clientAddress) {
        requireEnabled();
        consumeAlone(PREVIEW_SCOPE, clientAddress, 30, TEN_MINUTES);
        return readTransaction.execute(status -> {
            Invitation invitation = repository.findByTokenHash(tokenHash(request.token()))
                    .orElseThrow(ApiException::invitationNotFound);
            Instant now = clock.instant();
            String state = invitation.effectiveStatus(now);
            boolean pending = "PENDING".equals(state);
            return new LinkPreviewResponse(
                    state,
                    invitation.expiresAt(),
                    pending ? tripOf(invitation) : null,
                    pending ? new ReceivedInvitationResponse.Inviter(invitation.inviterNickname()) : null);
        });
    }

    /** 링크로 참여. 사용자마다 10분 30회(없는 토큰도 센다). 만든 사람이나 멤버가 열면 링크를 쓰지 않는다. */
    public ResponseEntity<?> acceptLink(
            long userId, String idempotencyKey, InvitationTokenRequest request, String requestPath) {
        requireEnabled();
        return idempotent("Joining with a link", userId, "trip.invitation.link-accept:user:" + userId,
                idempotencyKey, request, requestPath, () -> {
                    repository.lockUsersShared(List.of(userId));
                    consumeHere(LINK_ACCEPT_SCOPE, Long.toString(userId), 30, TEN_MINUTES);
                    Invitation seen = repository.findByTokenHash(tokenHash(request.token()))
                            .orElseThrow(ApiException::invitationNotFound);
                    return ResponseEntity.ok(join(userId, seen, true));
                });
    }

    /**
     * 수락의 공통 부분. 사용자 행(나, 초대한 사람) → 여행 행 → 초대 행 순서로 잠근 뒤 상태와 인원을 다시 본다.
     *
     * @param seen 잠그기 전에 읽은 초대. 여행과 초대한 사람만 쓰고 상태는 잠근 뒤 다시 읽는다.
     */
    private InvitationAcceptResponse join(long userId, Invitation seen, boolean link) {
        List<Long> users = new ArrayList<>(List.of(userId));
        if (seen.inviterUserId() != null) {
            users.add(seen.inviterUserId());
        }
        repository.lockUsersShared(users);
        Optional<TripRecord> locked = tripRepository.lockActiveTripById(seen.tripId());
        if (locked.isEmpty()) {
            throw ApiException.invitationCancelled();
        }
        TripRecord trip = locked.get();
        Invitation invitation = repository.find(seen.id(), true).orElseThrow(ApiException::invitationCancelled);
        Instant now = clock.instant();
        if (trip.userId() == userId || repository.isMember(trip.id(), userId)) {
            // 앱 초대는 받은 사람이 이미 함께하니 수락으로 닫는다. 링크는 다른 사람이 쓸 수 있게 그대로 둔다.
            if (!link && "PENDING".equals(invitation.effectiveStatus(now))) {
                repository.accept(invitation.id(), userId, now);
            }
            return accepted(trip, userId, true);
        }
        switch (invitation.effectiveStatus(now)) {
            case "PENDING" -> { }
            case "EXPIRED" -> {
                repository.close(invitation.id(), "EXPIRED", now);
                throw ApiException.invitationExpired();
            }
            case "CANCELLED" -> throw ApiException.invitationCancelled();
            case "ACCEPTED" -> throw link ? ApiException.invitationAlreadyUsed() : ApiException.invitationNotPending();
            default -> throw ApiException.invitationNotPending();
        }
        // 이 초대가 자리 하나를 잡고 있다. 멤버가 되면 그 자리를 쓴다.
        if (1 + repository.countMembersLocked(trip.id()) + 1 > properties.maxMembers()) {
            throw ApiException.tripMemberLimit();
        }
        repository.insertMember(trip.id(), userId, invitation.inviterUserId(), now);
        repository.accept(invitation.id(), userId, now);
        return accepted(tripRepository.lockActiveTripById(trip.id()).orElseThrow(), userId, false);
    }

    private InvitationAcceptResponse accepted(TripRecord trip, long userId, boolean alreadyMember) {
        return new InvitationAcceptResponse(
                Long.toString(trip.id()), alreadyMember, tripViews.of(trip, userId, tripAccess.today()));
    }

    // ---- 도움 ----

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw ApiException.tripSharingUnavailable();
        }
    }

    /** 만든 사람 + 멤버 + 대기 중 초대 + 새 초대가 최대 인원 이하. 여행 행을 잠근 뒤 부른다. */
    private void requireRoomForInvitation(long tripId, Instant now) {
        int taken = 1 + repository.countMembersLocked(tripId) + repository.countPending(tripId, now);
        if (taken + 1 > properties.maxMembers()) {
            throw ApiException.tripMemberLimit();
        }
    }

    private UserAccount findInvitee(String loginId) {
        return authRepository.findUserByLoginId(loginId.trim()).orElseThrow(ApiException::userNotFound);
    }

    private Invitation requireMine(long userId, long invitationId) {
        return repository.find(invitationId, false)
                .filter(row -> "USER".equals(row.channel()) && row.inviteeUserId() != null
                        && row.inviteeUserId() == userId)
                .orElseThrow(ApiException::notFound);
    }

    /**
     * 멱등 저장소의 트랜잭션 하나로 실행하고, 교착하면 그 트랜잭션 전체를 처음부터 다시 한다.
     * <ul>
     *   <li>횟수는 같은 트랜잭션에서 센다. 작업이 4xx로 끝나도 응답이 저장되며 커밋되므로 센다. 같은 키의 재전송은
     *       저장된 응답을 돌려주고 다시 세지 않는다. 교착이나 서버 오류로 롤백된 시도는 세지 않는다.</li>
     *   <li>429는 저장하지 않는다. 예약 행까지 롤백되어 같은 키로 나중에 다시 보낼 수 있다. 거절된 요청은 원래
     *       세지 않으므로 롤백해도 잃는 것이 없다.</li>
     * </ul>
     */
    private ResponseEntity<?> idempotent(
            String operation, long userId, String scope, String idempotencyKey, Object request, String requestPath,
            java.util.function.Supplier<ResponseEntity<?>> work) {
        try {
            return LockRetry.run(operation, () -> idempotencyStore.execute(
                    userId, scope, idempotencyKey, request, requestPath, true, work));
        } catch (RateLimited limited) {
            throw limited.problem;
        }
    }

    /** 지금 트랜잭션에서 센다. 한도를 넘으면 그 트랜잭션을 롤백시키고 바깥에서 429로 바꾼다. */
    private void consumeHere(String scope, String value, int max, Duration window) {
        long retryAfter = rateLimiter.consume(scope, value, max, window, clock.instant());
        if (retryAfter > 0) {
            throw new RateLimited(tooMany(retryAfter));
        }
    }

    /** 바깥 트랜잭션 없이 혼자 세고 커밋한다(아이디 확인, 미리보기). 뒤의 작업이 실패해도 센다. */
    private void consumeAlone(String scope, String value, int max, Duration window) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Rate limits must not open a second connection inside a transaction.");
        }
        Long retryAfter = limitTransaction.execute(status ->
                rateLimiter.consume(scope, value, max, window, clock.instant()));
        if (retryAfter != null && retryAfter > 0) {
            throw tooMany(retryAfter);
        }
    }

    private static ApiException tooMany(long retryAfter) {
        return ApiException.rateLimited(retryAfter, "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
    }

    /** 멱등 저장소가 응답으로 저장하지 않도록 ApiException이 아닌 예외로 트랜잭션을 빠져나온다. */
    private static final class RateLimited extends RuntimeException {
        private final ApiException problem;

        private RateLimited(ApiException problem) {
            super(null, null, false, false);
            this.problem = problem;
        }
    }

    private void notifyInvitee(long invitationId, TripRecord trip, long inviteeId, Instant now) {
        String inviterNickname = sharingRepository.profiles(List.of(trip.userId())).values().stream()
                .map(TripSharingRepository.Profile::nickname).findFirst().orElse(null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("invitationId", Long.toString(invitationId));
        payload.put("tripName", trip.name());
        payload.put("startDate", trip.startDate().toString());
        payload.put("endDate", trip.endDate().toString());
        payload.put("inviterNickname", inviterNickname);
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Notification payload could not be serialized.", exception);
        }
        OptionalLong id = notificationRepository.insertIfAbsent(
                inviteeId, trip.id(), null, "TRIP_INVITATION", "trip-invitation:" + invitationId,
                "여행에 초대받았어요",
                (inviterNickname == null ? "" : inviterNickname + " 님이 ") + "'" + trip.name() + "'에 초대했어요",
                json, now);
        id.ifPresent(notificationId -> webPushDispatcher.dispatchAfterCommit(notificationId, inviteeId));
    }

    private InvitationResponse toSent(Invitation invitation, String token) {
        InvitationResponse.Invitee invitee = "USER".equals(invitation.channel())
                ? new InvitationResponse.Invitee(
                        invitation.inviteeNickname(), PersonResponse.mask(invitation.inviteeLoginId()))
                : null;
        return new InvitationResponse(
                Long.toString(invitation.id()),
                invitation.channel(),
                invitation.effectiveStatus(clock.instant()),
                invitee,
                token,
                invitation.createdAt(),
                invitation.expiresAt());
    }

    private static ReceivedInvitationResponse toReceived(Invitation invitation, Instant now) {
        return new ReceivedInvitationResponse(
                Long.toString(invitation.id()),
                invitation.effectiveStatus(now),
                invitation.expiresAt(),
                invitation.tripDeleted() ? null : tripOf(invitation),
                new ReceivedInvitationResponse.Inviter(invitation.inviterNickname()));
    }

    private static ReceivedInvitationResponse.Trip tripOf(Invitation invitation) {
        return new ReceivedInvitationResponse.Trip(invitation.tripName(), invitation.startDate(), invitation.endDate());
    }

    /** 링크 토큰의 SHA-256. 토큰은 32바이트 난수라 소금 없이도 거꾸로 찾을 수 없다. */
    static byte[] tokenHash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
