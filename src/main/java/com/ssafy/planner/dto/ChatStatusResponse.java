package com.ssafy.planner.dto;

import java.util.List;

/** openapi `ChatStatus`. */
public record ChatStatusResponse(
        boolean available,
        String unavailableReason,
        boolean weatherAvailable,
        int maxMessageLength,
        int retentionDays,
        ChatUsageResponse usage,
        List<QuickQuestion> quickQuestions) {
    public record QuickQuestion(String id, String text, boolean requiresTrip) {
    }
}
