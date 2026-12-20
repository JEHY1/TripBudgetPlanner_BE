package com.ssafy.planner.dto;

import java.util.List;

/** openapi `ChatMessagePage`. */
public record ChatMessagePageResponse(List<ChatMessageResponse> items, String nextCursor) {
}
