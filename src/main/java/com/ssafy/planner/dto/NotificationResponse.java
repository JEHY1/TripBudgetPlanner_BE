package com.ssafy.planner.dto;

import java.time.Instant;
import tools.jackson.databind.JsonNode;

/** openapi `Notification`. */
public record NotificationResponse(
        String id,
        String type,
        String tripId,
        String reportId,
        String dedupeKey,
        String title,
        String body,
        int payloadVersion,
        JsonNode payload,
        Instant createdAt,
        Instant readAt) {
}
