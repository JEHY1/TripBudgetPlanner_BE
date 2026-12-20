package com.ssafy.planner.dto;

/** openapi `ChatMessageResult`. */
public record ChatMessageResultResponse(
        ChatConversationResponse conversation, ChatMessageResponse message, ChatUsageResponse usage) {
}
