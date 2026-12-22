package com.ssafy.planner.service;

import com.ssafy.planner.config.ChatProperties;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.ChatConversationRecord;
import com.ssafy.planner.model.ChatTurnRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.repository.ChatRepository.CompletedTurn;
import com.ssafy.planner.repository.DailyCallCounterRepository;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 질문의 접수, 완료, 실패를 짧은 트랜잭션으로 기록한다. AI와 외부 API는 이 트랜잭션들 사이에서 부른다.
 * 잠금 순서는 사용자 → 하루 사용량 → 여행 → 대화 → 질문 → 서비스 전체 사용량이다. 탈퇴는 사용자부터, 여행 삭제는 여행부터
 * 같은 순서로 잠근다.
 */
@Component
public class ChatTurnStore {
    /** 서비스 전체 질문 수를 세는 daily_call_counters의 키. */
    static final String SERVICE_COUNTER = "chat:questions";

    private final ChatRepository repository;
    private final DailyCallCounterRepository counters;
    private final TripAccess tripAccess;
    private final ChatProperties properties;
    private final Clock clock;

    ChatTurnStore(
            ChatRepository repository,
            DailyCallCounterRepository counters,
            TripAccess tripAccess,
            ChatProperties properties,
            Clock clock) {
        this.repository = repository;
        this.counters = counters;
        this.tripAccess = tripAccess;
        this.properties = properties;
        this.clock = clock;
    }

    public record Request(long userId, byte[] keyDigest, byte[] fingerprint, Long conversationId, Long tripId) {
    }

    /**
     * replay가 있으면 이미 답한 질문이고 나머지 값은 쓰지 않는다.
     *
     * @param conversationId 이어 갈 대화. 그 여행의 대화가 아직 없으면 null
     */
    public record Started(
            long turnId, LocalDate usageDate, TripRecord trip, Long conversationId, ChatTurnRecord replay) {
    }

    /** 보관 기간이 지나지 않은 대화의 마지막 질문은 이 시각보다 뒤다. */
    public Instant aliveAfter() {
        return now().minus(Duration.ofDays(properties.retentionDays()));
    }

    public ChatConversationRecord requireConversation(long userId, long conversationId) {
        return repository.findConversation(conversationId, userId, aliveAfter())
                .orElseThrow(() -> ApiException.chatNotFound("conversationId"));
    }

    /** 같은 키의 질문이 있으면: 성공은 저장된 답, 실패는 같은 오류, 처리 중이면 409. */
    public Optional<ChatTurnRecord> replay(Request request) {
        ChatTurnRecord turn = repository.findTurnByKey(request.userId(), request.keyDigest()).orElse(null);
        if (turn == null) {
            return Optional.empty();
        }
        if (!MessageDigest.isEqual(turn.requestFingerprint(), request.fingerprint())) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "같은 키로 다른 요청을 보낼 수 없습니다.");
        }
        return switch (turn.state()) {
            case "SUCCEEDED" -> Optional.of(turn);
            case "FAILED" -> throw failure(turn.errorCode());
            default -> throw isStale(turn) ? ApiException.chatTimeout() : ApiException.chatSameRequestInProgress();
        };
    }

    static ApiException failure(String errorCode) {
        return switch (errorCode) {
            case "CHAT_TIMEOUT" -> ApiException.chatTimeout();
            case ChatRepository.CONVERSATION_DELETED -> ApiException.chatNotFound("conversationId");
            case ChatRepository.TRIP_DELETED -> ApiException.chatNotFound("tripId");
            default -> ApiException.chatAiError();
        };
    }

    /** 한도를 확인하고 세면서 질문을 접수한다. 거절하면 모두 되돌아가 횟수가 늘지 않는다. */
    @Transactional
    public Started begin(Request request) {
        long userId = request.userId();
        LocalDate today = LocalDate.now(clock);
        if (!repository.lockUserShared(userId)) {
            throw ApiException.unauthorized();
        }
        int used = repository.lockUsage(userId, today);
        Optional<ChatTurnRecord> replay = replay(request);
        if (replay.isPresent()) {
            return new Started(0, today, null, null, replay.get());
        }
        List<ChatTurnRecord> unfinished = repository.findInProgress(userId);
        if (!unfinished.stream().allMatch(this::isStale)) {
            throw ApiException.chatInProgress();
        }
        TripRecord trip = request.tripId() == null ? null : requireTrip(userId, request.tripId());
        Long conversationId = findConversation(request);
        unfinished.forEach(turn -> repository.failTurn(turn.id(), "CHAT_TIMEOUT", now()));
        if (used >= properties.dailyLimitPerUser()) {
            throw ApiException.chatDailyLimitExceeded(secondsToMidnight());
        }
        repository.addUsage(userId, today, 1);
        long turnId = repository.insertTurn(
                userId, conversationId, request.keyDigest(), request.fingerprint(), now());
        // 모든 사용자가 함께 쓰는 행이므로 잠그는 시간이 짧도록 마지막에 센다.
        if (!counters.tryIncrement(SERVICE_COUNTER, today, properties.dailyLimitTotal())) {
            throw ApiException.chatServiceLimitExceeded(secondsToMidnight());
        }
        return new Started(turnId, today, trip, conversationId, null);
    }

    /**
     * 이어 갈 대화를 정하고 잠근다. 대화 ID가 없으면 그 여행의 대화를 찾고, 그것도 없으면 null이다.
     * 보낸 대화가 다른 여행의 것이면 409.
     */
    private Long findConversation(Request request) {
        long scope = ChatConversationRecord.scopeOf(request.tripId());
        if (request.conversationId() == null) {
            return repository.findConversationInScope(request.userId(), scope, aliveAfter())
                    .map(ChatConversationRecord::id)
                    .filter(id -> repository.lockConversation(id, request.userId(), aliveAfter()))
                    .orElse(null);
        }
        ChatConversationRecord conversation = requireConversation(request.userId(), request.conversationId());
        if (!Objects.equals(conversation.scopeTripId(), scope)) {
            throw ApiException.chatTripMismatch();
        }
        if (!repository.lockConversation(conversation.id(), request.userId(), aliveAfter())) {
            throw ApiException.chatNotFound("conversationId");
        }
        return conversation.id();
    }

    public TripRecord requireTrip(long userId, long tripId) {
        try {
            return tripAccess.require(userId, tripId, TripPermission.READ);
        } catch (ApiException exception) {
            throw ApiException.chatNotFound("tripId");
        }
    }

    /** 여행 삭제와 겹치지 않게 여행 행을 잠근다. 먼저 삭제됐으면 404. */
    private void lockTrip(Request request) {
        if (request.tripId() == null) {
            return;
        }
        try {
            tripAccess.lockOnly(request.userId(), request.tripId(), TripPermission.READ);
        } catch (ApiException exception) {
            throw ApiException.chatNotFound("tripId");
        }
    }

    /**
     * 질문한 여행의 대화에 답을 저장한다. 답하는 동안 여행이나 대화를 지웠으면 404, 탈퇴했으면 401이고 아무것도 저장하지 않는다.
     */
    @Transactional
    public void complete(Request request, Started started, String title, CompletedTurn turn) {
        if (!repository.lockUserShared(request.userId())) {
            throw ApiException.unauthorized();
        }
        lockTrip(request);
        Instant now = now();
        Long conversationId = started.conversationId();
        if (conversationId == null) {
            conversationId = repository.openConversation(
                    request.userId(), request.tripId(), title, now, aliveAfter());
        }
        if (!repository.touchConversation(conversationId, request.userId(), now)) {
            throw ApiException.chatNotFound("conversationId");
        }
        if (!repository.completeTurn(started.turnId(), conversationId, turn, now)) {
            throw ApiException.chatNotFound("conversationId");
        }
    }

    /** 횟수는 그대로 두고 실패로 남긴다. 같은 키로 다시 보내면 같은 오류를 돌려준다. */
    @Transactional
    public void fail(Started started, String errorCode) {
        repository.failTurn(started.turnId(), errorCode, now());
    }

    /** 답은 만들었지만 여행이나 대화가 지워져 저장하지 못한 질문. 대화를 지울 때 이미 닫았으면 그대로 둔다. */
    @Transactional
    public void failUnsaved(Request request, Started started) {
        boolean tripDeleted = false;
        try {
            if (request.tripId() != null) {
                requireTrip(request.userId(), request.tripId());
            }
        } catch (ApiException exception) {
            tripDeleted = true;
        }
        repository.failTurn(started.turnId(),
                tripDeleted ? ChatRepository.TRIP_DELETED : ChatRepository.CONVERSATION_DELETED, now());
    }

    /** AI가 일을 시작하지 않고 끝난 질문은 기록을 지우고 횟수를 돌려준다. 같은 키로 다시 물을 수 있다. */
    @Transactional
    public void cancel(long userId, Started started) {
        if (repository.lockUserShared(userId)) {
            repository.addUsage(userId, started.usageDate(), -1);
            repository.deleteTurn(started.turnId());
        }
        counters.decrement(SERVICE_COUNTER, started.usageDate());
    }

    @Transactional
    public void delete(long userId, long conversationId) {
        if (!repository.lockUserShared(userId)
                || !repository.lockConversation(conversationId, userId, aliveAfter())) {
            throw ApiException.notFound();
        }
        repository.deleteConversation(conversationId);
    }

    @Transactional
    public void deleteAll(long userId) {
        if (repository.lockUserShared(userId)) {
            repository.lockConversations(userId);
            repository.deleteAllConversations(userId);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private long secondsToMidnight() {
        Instant midnight = LocalDate.now(clock).plusDays(1).atStartOfDay(clock.getZone()).toInstant();
        return Math.max(1, Duration.between(clock.instant(), midnight).toSeconds());
    }

    /** 서버가 멈추는 등으로 끝나지 못하고 남은 질문. */
    private boolean isStale(ChatTurnRecord turn) {
        return turn.createdAt().plus(properties.staleAfter()).isBefore(clock.instant());
    }
}
