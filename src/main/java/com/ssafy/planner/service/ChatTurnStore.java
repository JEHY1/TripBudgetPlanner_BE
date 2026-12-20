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
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 질문의 접수, 완료, 실패를 짧은 트랜잭션으로 기록한다. AI와 외부 API는 이 트랜잭션들 사이에서 부른다.
 * 잠금 순서는 사용자 → 하루 사용량 → 서비스 전체 사용량이며, 탈퇴와 같은 순서(사용자 먼저)를 지킨다.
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

    /** replay가 있으면 이미 답한 질문이고 나머지 값은 쓰지 않는다. */
    public record Started(long turnId, LocalDate usageDate, TripRecord trip, ChatTurnRecord replay) {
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
            case "DELETED" -> ApiException.chatNotFound("conversationId");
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
            return new Started(0, today, null, replay.get());
        }
        for (ChatTurnRecord running : repository.findInProgress(userId)) {
            if (!isStale(running)) {
                throw ApiException.chatInProgress();
            }
            repository.failTurn(running.id(), "CHAT_TIMEOUT", now());
        }
        TripRecord trip = request.tripId() == null ? null : requireTrip(userId, request.tripId());
        if (request.conversationId() != null) {
            requireConversation(userId, request.conversationId());
        }
        if (used >= properties.dailyLimitPerUser()) {
            throw ApiException.chatDailyLimitExceeded(secondsToMidnight());
        }
        repository.addUsage(userId, today, 1);
        long turnId = repository.insertTurn(
                userId, request.conversationId(), request.keyDigest(), request.fingerprint(), now());
        // 모든 사용자가 함께 쓰는 행이므로 잠그는 시간이 짧도록 마지막에 센다.
        if (!counters.tryIncrement(SERVICE_COUNTER, today, properties.dailyLimitTotal())) {
            throw ApiException.chatServiceLimitExceeded(secondsToMidnight());
        }
        return new Started(turnId, today, trip, null);
    }

    private TripRecord requireTrip(long userId, long tripId) {
        try {
            return tripAccess.requireOwned(userId, tripId);
        } catch (ApiException exception) {
            throw ApiException.chatNotFound("tripId");
        }
    }

    /** 답하는 동안 대화를 지웠으면 404, 탈퇴했으면 401이고 아무것도 저장하지 않는다. */
    @Transactional
    public void complete(Request request, Started started, String title, CompletedTurn turn) {
        if (!repository.lockUserShared(request.userId())) {
            throw ApiException.unauthorized();
        }
        Instant now = now();
        Long conversationId = request.conversationId();
        if (conversationId == null) {
            conversationId = repository.insertConversation(request.userId(), request.tripId(), title, now);
        } else if (!repository.touchConversation(conversationId, request.userId(), request.tripId(), now)) {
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
