package com.ssafy.planner.service;

import com.ssafy.planner.dto.NotificationFeedResponse;
import com.ssafy.planner.dto.NotificationPreferencesRequest;
import com.ssafy.planner.dto.NotificationPreferencesResponse;
import com.ssafy.planner.dto.NotificationResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.model.NotificationPreferenceRecord;
import com.ssafy.planner.model.NotificationRecord;
import com.ssafy.planner.repository.NotificationRepository;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class NotificationService {
    static final String TIME_ZONE = "Asia/Seoul";

    private final NotificationRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    NotificationService(NotificationRepository repository, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public NotificationFeedResponse feed(long userId, String cursor, int limit, boolean unreadOnly) {
        if (limit < 1 || limit > 100) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "limit", "RANGE", "limit은 1~100이어야 합니다.")));
        }
        NotificationRepository.Cursor after = cursor == null || cursor.isEmpty() ? null : decodeCursor(cursor);
        List<NotificationRecord> rows = repository.feed(userId, unreadOnly, after, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<NotificationRecord> page = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = hasMore ? encodeCursor(page.get(page.size() - 1)) : null;
        return new NotificationFeedResponse(
                page.stream().map(this::toResponse).toList(),
                nextCursor,
                repository.countUnread(userId));
    }

    @Transactional(readOnly = true)
    public NotificationResponse get(long userId, long notificationId) {
        return toResponse(repository.find(userId, notificationId).orElseThrow(ApiException::notFound));
    }

    /** 최초 1회만 `readAt`을 설정한다. 반복 호출은 같은 결과. */
    @Transactional
    public NotificationResponse markRead(long userId, long notificationId) {
        repository.find(userId, notificationId).orElseThrow(ApiException::notFound);
        repository.markRead(userId, notificationId, clock.instant());
        return toResponse(repository.find(userId, notificationId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public NotificationPreferencesResponse preferences(long userId) {
        return toResponse(repository.findPreferences(userId).orElse(NotificationPreferenceRecord.DEFAULT));
    }

    @Transactional
    public NotificationPreferencesResponse replacePreferences(long userId, NotificationPreferencesRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        boolean daily = requiredBoolean("dailyReportInAppEnabled", request.dailyReportInAppEnabled(), errors);
        boolean budget80 = requiredBoolean("budget80Enabled", request.budget80Enabled(), errors);
        boolean exceeded = requiredBoolean("budgetExceededEnabled", request.budgetExceededEnabled(), errors);
        boolean target = requiredBoolean("dailyTargetExceededEnabled", request.dailyTargetExceededEnabled(), errors);
        JsonNode timeZone = request.timeZone();
        if (timeZone != null && !(timeZone.isString() && TIME_ZONE.equals(timeZone.asString()))) {
            errors.add(RequestValues.fieldError("timeZone", "READ_ONLY", "timeZone은 Asia/Seoul만 지원합니다."));
        }
        RequestValues.throwIfInvalid(errors);
        NotificationPreferenceRecord saved =
                new NotificationPreferenceRecord(daily, budget80, exceeded, target, TIME_ZONE);
        repository.savePreferences(userId, saved, clock.instant());
        return toResponse(saved);
    }

    private static boolean requiredBoolean(
            String field,
            JsonNode value,
            List<ProblemResponse.FieldErrorDetail> errors) {
        if (value == null || !value.isBoolean()) {
            errors.add(RequestValues.fieldError(
                    field, value == null ? "REQUIRED" : "INVALID_TYPE", "true 또는 false가 필요합니다."));
            return false;
        }
        return value.asBoolean();
    }

    static String encodeCursor(NotificationRecord last) {
        String raw = last.createdAt().toEpochMilli() + ":" + last.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.US_ASCII));
    }

    static NotificationRepository.Cursor decodeCursor(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            String[] parts = raw.split(":");
            if (parts.length == 2) {
                return new NotificationRepository.Cursor(
                        Instant.ofEpochMilli(Long.parseLong(parts[0])), Long.parseLong(parts[1]));
            }
        } catch (IllegalArgumentException exception) {
            // 아래에서 같은 오류로 응답한다.
        }
        throw ApiException.validation(List.of(RequestValues.fieldError("cursor", "INVALID_CURSOR", "커서가 올바르지 않습니다.")));
    }

    private NotificationResponse toResponse(NotificationRecord notification) {
        JsonNode payload;
        try {
            payload = objectMapper.readTree(notification.payload());
        } catch (JacksonException exception) {
            throw new IllegalStateException("Stored notification payload is invalid.", exception);
        }
        return new NotificationResponse(
                Long.toString(notification.id()),
                notification.type(),
                notification.tripId() == null ? null : Long.toString(notification.tripId()),
                notification.reportId() == null ? null : Long.toString(notification.reportId()),
                notification.dedupeKey(),
                notification.title(),
                notification.body(),
                notification.payloadVersion(),
                payload,
                notification.createdAt(),
                notification.readAt());
    }

    private static NotificationPreferencesResponse toResponse(NotificationPreferenceRecord preferences) {
        return new NotificationPreferencesResponse(
                preferences.dailyReportInAppEnabled(),
                preferences.budget80Enabled(),
                preferences.budgetExceededEnabled(),
                preferences.dailyTargetExceededEnabled(),
                TIME_ZONE);
    }
}
