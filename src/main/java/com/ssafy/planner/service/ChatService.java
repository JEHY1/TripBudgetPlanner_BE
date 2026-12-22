package com.ssafy.planner.service;

import com.ssafy.planner.config.ChatProperties;
import com.ssafy.planner.dto.ChatConversationPageResponse;
import com.ssafy.planner.dto.ChatConversationResponse;
import com.ssafy.planner.dto.ChatMessagePageResponse;
import com.ssafy.planner.dto.ChatMessageRequest;
import com.ssafy.planner.dto.ChatMessageResultResponse;
import com.ssafy.planner.dto.ChatStatusResponse;
import com.ssafy.planner.dto.ChatStatusResponse.QuickQuestion;
import com.ssafy.planner.dto.ChatUsageResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.external.ChatAiClient;
import com.ssafy.planner.external.ChatAiException;
import com.ssafy.planner.model.ChatConversationRecord;
import com.ssafy.planner.model.ChatPlaceRecord;
import com.ssafy.planner.model.ChatTurnRecord;
import com.ssafy.planner.repository.ChatPlaceRepository;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.repository.ChatRepository.CompletedTurn;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.service.ChatAnswerEngine.Answer;
import com.ssafy.planner.service.ChatAnswerEngine.Recommendation;
import com.ssafy.planner.service.ChatAnswerEngine.Usage;
import com.ssafy.planner.service.ChatTurnStore.Request;
import com.ssafy.planner.service.ChatTurnStore.Started;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** 여행 도우미 챗봇(결정 D42). AI를 부르는 동안 DB 연결을 잡지 않도록 이 클래스에는 트랜잭션을 걸지 않는다. */
@Service
public class ChatService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatService.class);
    private static final String NO_TRIP_PARAMETER = "none";
    private static final int MAX_TITLE_LENGTH = 60;
    /** 앞 대화는 최근 질문 몇 개와 글자 수 안에서만 AI에 보낸다. 넘는 오래된 부분은 버리고 추천한 장소만 따로 알린다. */
    private static final int HISTORY_TURNS = 6;
    private static final int HISTORY_ANSWER_LENGTH = 800;
    private static final int HISTORY_TOTAL_LENGTH = 6000;
    private static final int PLACE_MEMORY_TURNS = 20;
    private static final int MAX_PREVIOUS_PLACES = 20;
    private static final List<QuickQuestion> QUICK_QUESTIONS = List.of(
            new QuickQuestion("RAINY_DAY", "비 오는 날 가기 좋은 실내 장소를 추천해 줘", true),
            new QuickQuestion("TRIP_WEATHER", "내 여행 기간 날씨를 알려 줘", true),
            new QuickQuestion("TRIP_FESTIVALS", "여행 기간에 열리는 축제가 있어?", true),
            new QuickQuestion("NEARBY", "담아 둔 장소 근처에 들를 만한 곳이 있어?", true),
            new QuickQuestion("FESTIVALS_NOW", "지금 열리고 있는 축제를 알려 줘", false),
            new QuickQuestion("APP_HELP", "영수증으로 소비를 기록하는 방법을 알려 줘", false));

    private final ChatProperties properties;
    private final ChatAiClient aiClient;
    private final ChatAnswerEngine engine;
    private final ChatTurnStore store;
    private final ChatMessageAssembler assembler;
    private final ChatRepository repository;
    private final ChatPlaceRepository placeRepository;
    private final DailyCallCounterRepository counters;
    private final ChatWeatherService weatherService;
    private final TripIdempotencyCrypto crypto;
    private final Clock clock;
    private final Semaphore slots;

    ChatService(
            ChatProperties properties,
            ChatAiClient aiClient,
            ChatAnswerEngine engine,
            ChatTurnStore store,
            ChatMessageAssembler assembler,
            ChatRepository repository,
            ChatPlaceRepository placeRepository,
            DailyCallCounterRepository counters,
            ChatWeatherService weatherService,
            TripIdempotencyCrypto crypto,
            Clock clock) {
        this.properties = properties;
        this.aiClient = aiClient;
        this.engine = engine;
        this.store = store;
        this.assembler = assembler;
        this.repository = repository;
        this.placeRepository = placeRepository;
        this.counters = counters;
        this.weatherService = weatherService;
        this.crypto = crypto;
        this.clock = clock;
        this.slots = new Semaphore(properties.maxConcurrent(), true);
    }

    public record AskResult(ChatMessageResultResponse body, boolean replayed) {
    }

    public ChatStatusResponse status(long userId) {
        boolean serviceLeft = counters.count(ChatTurnStore.SERVICE_COUNTER, LocalDate.now(clock))
                < properties.dailyLimitTotal();
        String reason = !enabled() ? "NOT_CONFIGURED" : serviceLeft ? null : "SERVICE_LIMIT_REACHED";
        return new ChatStatusResponse(reason == null, reason, weatherService.available(),
                ChatMessageRequest.MAX_LENGTH, properties.retentionDays(), usage(userId), QUICK_QUESTIONS);
    }

    public AskResult ask(long userId, String rawKey, ChatMessageRequest body) {
        Request request = parse(userId, TripIdempotencyStore.normalizeKey(rawKey), body);
        // 답을 받지 못해 다시 보낸 질문은 챗봇이 꺼졌거나 붐벼도 저장된 답을 돌려준다.
        Optional<ChatTurnRecord> replay = store.replay(request);
        if (replay.isPresent()) {
            return new AskResult(result(userId, replay.get()), true);
        }
        if (!enabled()) {
            throw ApiException.chatUnavailable();
        }
        if (!acquireSlot()) {
            throw ApiException.chatBusy();
        }
        try {
            Started started = begin(request);
            if (started.replay() != null) {
                return new AskResult(result(userId, started.replay()), true);
            }
            answer(request, started, body.message().strip());
            return new AskResult(result(userId, store.replay(request)
                    .orElseThrow(() -> ApiException.chatNotFound("conversationId"))), false);
        } finally {
            slots.release();
        }
    }

    private Started begin(Request request) {
        try {
            return store.begin(request);
        } catch (DuplicateKeyException exception) {
            // 자정을 사이에 두고 같은 키가 동시에 들어온 경우.
            throw ApiException.chatSameRequestInProgress();
        }
    }

    private void answer(Request request, Started started, String question) {
        long startedAt = System.nanoTime();
        Usage usage = new Usage();
        String result = "SUCCEEDED";
        try {
            Answer answer = engine.answer(context(started, startedAt), question, usage);
            String title = ChatText.singleLine(question, MAX_TITLE_LENGTH);
            store.complete(request, started, title.isEmpty() ? "새 대화" : title, new CompletedTurn(
                    question, answer.text(), assembler.writePlaces(answer.places()),
                    assembler.writeNotices(answer.notices()), assembler.writeSources(answer.sources()),
                    usage.promptTokens, usage.completionTokens, elapsedMillis(startedAt)));
        } catch (ApiException exception) {
            // 답하는 동안 여행이나 대화를 지웠거나 탈퇴했다. AI는 이미 썼으므로 횟수는 그대로다.
            result = exception.code();
            closeQuietly(() -> store.failUnsaved(request, started));
            throw exception;
        } catch (ChatAiException exception) {
            result = exception.kind() + ":" + exception.code();
            if (exception.kind() == ChatAiException.Kind.REFUSED && usage.answeredCalls == 0) {
                closeQuietly(() -> store.cancel(request.userId(), started));
                throw ApiException.chatAiError();
            }
            String errorCode = exception.kind() == ChatAiException.Kind.TIMEOUT ? "CHAT_TIMEOUT" : "CHAT_AI_ERROR";
            closeQuietly(() -> store.fail(started, errorCode));
            throw ChatTurnStore.failure(errorCode);
        } catch (RuntimeException exception) {
            result = "ERROR:" + exception.getClass().getSimpleName();
            closeQuietly(() -> {
                if (usage.answeredCalls == 0) {
                    store.cancel(request.userId(), started);
                } else {
                    store.fail(started, "CHAT_AI_ERROR");
                }
            });
            throw ApiException.chatAiError();
        } finally {
            // 질문, 답변, 도구 인자, 사용자 ID는 남기지 않는다.
            LOGGER.info(
                    "Chat question: result={} aiCalls={} toolCalls={} promptTokens={} completionTokens={} elapsedMs={}",
                    result, usage.answeredCalls, usage.toolCalls, usage.promptTokens, usage.completionTokens,
                    elapsedMillis(startedAt));
        }
    }

    /** 정리에 실패해도 원래 오류로 응답한다. 남은 처리 중 기록은 시간이 지나면 중단된 것으로 본다. */
    private static void closeQuietly(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException exception) {
            LOGGER.error("Chat question cleanup failed: {}", exception.getClass().getName());
        }
    }

    private ChatContext context(Started started, long startedAt) {
        Deque<ChatContext.Exchange> history = new ArrayDeque<>();
        Set<Long> placeIds = new LinkedHashSet<>();
        if (started.conversationId() != null) {
            List<ChatTurnRecord> turns = repository.listTurns(started.conversationId(), null, PLACE_MEMORY_TURNS);
            int length = 0;
            for (int i = 0; i < turns.size(); i++) {
                ChatTurnRecord turn = turns.get(i);
                String answer = ChatText.truncate(turn.answer(), HISTORY_ANSWER_LENGTH);
                length += turn.question().length() + answer.length();
                if (i < HISTORY_TURNS && length <= HISTORY_TOTAL_LENGTH) {
                    history.addFirst(new ChatContext.Exchange(turn.question(), answer));
                }
                for (Recommendation place : assembler.readPlaces(turn)) {
                    if (placeIds.size() < MAX_PREVIOUS_PLACES) {
                        placeIds.add(place.placeId());
                    }
                }
            }
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (ChatPlaceRecord place : placeRepository.findActive(placeIds)) {
            names.put(place.id(), place.name());
        }
        Map<Long, String> previousPlaces = new LinkedHashMap<>();
        placeIds.stream().filter(names::containsKey).forEach(id -> previousPlaces.put(id, names.get(id)));
        long deadline = startedAt + properties.totalTimeout().toNanos();
        return new ChatContext(started.trip(), LocalDate.now(clock), List.copyOf(history), previousPlaces,
                started.turnId(), () -> Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
    }

    private Request parse(long userId, String key, ChatMessageRequest body) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        Long conversationId = nullableId(body.conversationId(), "conversationId", errors);
        Long tripId = nullableId(body.tripId(), "tripId", errors);
        RequestValues.throwIfInvalid(errors);
        return new Request(userId, crypto.digest("chat-key:" + key),
                crypto.digest("chat-message\n" + conversationId + "\n" + tripId + "\n" + body.message()),
                conversationId, tripId);
    }

    private static Long nullableId(JsonNode value, String field, List<ProblemResponse.FieldErrorDetail> errors) {
        if (value != null && value.isNull()) {
            return null;
        }
        Long id = RequestValues.parseIdOrNull(value);
        if (id == null) {
            errors.add(RequestValues.fieldError(field, "INVALID_ID", "ID는 양의 10진 문자열 또는 null이어야 합니다."));
        }
        return id;
    }

    private boolean enabled() {
        return properties.enabled() && aiClient.available();
    }

    private boolean acquireSlot() {
        try {
            return slots.tryAcquire(properties.concurrencyWait().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private ChatMessageResultResponse result(long userId, ChatTurnRecord turn) {
        ChatConversationRecord conversation = store.requireConversation(userId, turn.conversationId());
        return new ChatMessageResultResponse(
                toResponse(conversation),
                assembler.toResponses(List.of(turn), LocalDate.now(clock)).get(0),
                usage(userId));
    }

    private ChatUsageResponse usage(long userId) {
        LocalDate today = LocalDate.now(clock);
        int remaining = Math.max(0, properties.dailyLimitPerUser() - repository.usage(userId, today));
        return new ChatUsageResponse(properties.dailyLimitPerUser(), remaining,
                today.plusDays(1).atStartOfDay(clock.getZone()).toInstant());
    }

    /** tripId는 여행 ID, {@code none}("여행 없음"), 또는 null(전체). */
    public ChatConversationPageResponse listConversations(long userId, String tripId, String cursor, int limit) {
        TimeIdCursor.requireLimit(limit);
        TimeIdCursor decoded = TimeIdCursor.decodeOrNull(cursor);
        Long scope = scope(userId, tripId);
        List<ChatConversationRecord> rows = repository.listConversations(
                userId, scope, store.aliveAfter(), decoded, limit + 1);
        List<ChatConversationRecord> page = rows.subList(0, Math.min(limit, rows.size()));
        String next = rows.size() <= limit ? null
                : new TimeIdCursor(page.get(limit - 1).lastMessageAt(), page.get(limit - 1).id()).encode();
        return new ChatConversationPageResponse(page.stream().map(this::toResponse).toList(), next);
    }

    private Long scope(long userId, String tripId) {
        if (tripId == null) {
            return null;
        }
        if (NO_TRIP_PARAMETER.equals(tripId)) {
            return ChatConversationRecord.NO_TRIP;
        }
        Long id = RequestValues.parseIdOrNull(tripId);
        if (id == null) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "tripId", "INVALID_ID", "tripId는 양의 10진 문자열 또는 none이어야 합니다.")));
        }
        return store.requireTrip(userId, id).id();
    }

    public ChatMessagePageResponse listMessages(long userId, long conversationId, String cursor, int limit) {
        TimeIdCursor.requireLimit(limit);
        TimeIdCursor decoded = TimeIdCursor.decodeOrNull(cursor);
        store.requireConversation(userId, conversationId);
        List<ChatTurnRecord> rows = repository.listTurns(conversationId, decoded, limit + 1);
        List<ChatTurnRecord> page = rows.subList(0, Math.min(limit, rows.size()));
        String next = rows.size() <= limit ? null
                : new TimeIdCursor(page.get(limit - 1).createdAt(), page.get(limit - 1).id()).encode();
        return new ChatMessagePageResponse(assembler.toResponses(page, LocalDate.now(clock)), next);
    }

    public void deleteConversation(long userId, long conversationId) {
        store.delete(userId, conversationId);
    }

    public void deleteAllConversations(long userId) {
        store.deleteAll(userId);
    }

    private ChatConversationResponse toResponse(ChatConversationRecord conversation) {
        Instant expiresAt = conversation.lastMessageAt().plus(Duration.ofDays(properties.retentionDays()));
        return new ChatConversationResponse(
                Long.toString(conversation.id()), conversation.title(), Objects.toString(conversation.tripId(), null),
                conversation.createdAt(), conversation.lastMessageAt(), expiresAt);
    }

    private static long elapsedMillis(long startedAt) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }
}
