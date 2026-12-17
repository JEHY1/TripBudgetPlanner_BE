package com.ssafy.planner.dto;

import java.util.List;

/** openapi `NotificationFeed`. */
public record NotificationFeedResponse(List<NotificationResponse> items, String nextCursor, long unreadCount) {
}
