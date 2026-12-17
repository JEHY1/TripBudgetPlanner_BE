package com.ssafy.planner.model;

import java.time.Instant;

public record NotificationRecord(
        long id,
        long userId,
        Long tripId,
        Long reportId,
        String type,
        String dedupeKey,
        String title,
        String body,
        int payloadVersion,
        String payload,
        Instant createdAt,
        Instant readAt) {
}
