package com.ssafy.planner.model;

import java.time.Instant;

/** tripId는 마지막 질문에서 고른 여행. 여행이 삭제됐으면 null이다. */
public record ChatConversationRecord(long id, Long tripId, String title, Instant createdAt, Instant lastMessageAt) {
}
