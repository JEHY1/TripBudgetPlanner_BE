package com.ssafy.planner.dto;

import java.util.List;

/** openapi `ChatConversationPage`. */
public record ChatConversationPageResponse(List<ChatConversationResponse> items, String nextCursor) {
}
