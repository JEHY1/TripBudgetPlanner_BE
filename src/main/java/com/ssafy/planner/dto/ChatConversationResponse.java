package com.ssafy.planner.dto;

import java.time.Instant;

/** openapi `ChatConversation`. */
public record ChatConversationResponse(
        String id, String title, String tripId, Instant createdAt, Instant lastMessageAt, Instant expiresAt) {
}
