package com.ssafy.planner.dto;

import java.time.Instant;
import java.util.List;

/** openapi `ChatMessage`. 질문 하나와 답변. */
public record ChatMessageResponse(
        String id,
        String question,
        String answer,
        List<ChatPlaceCardResponse> places,
        List<String> notices,
        List<SourceCredit> sources,
        Instant createdAt) {
    public record SourceCredit(String code, String label, Instant issuedAt) {
    }
}
