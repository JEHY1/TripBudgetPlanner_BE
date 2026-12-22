package com.ssafy.planner.model;

import java.time.Instant;

/**
 * 여행마다 하나인 대화(결정 D43).
 *
 * @param tripId 대화의 여행. "여행 없음"이거나 여행이 삭제됐으면 null
 * @param scopeTripId 대화가 속한 묶음. 여행 ID 또는 {@link #NO_TRIP}. 이미 삭제된 여행의 옛 대화처럼 묶음에 들지 않으면 null
 */
public record ChatConversationRecord(
        long id, Long tripId, Long scopeTripId, String title, Instant createdAt, Instant lastMessageAt) {
    /** "여행 없음" 대화의 묶음. */
    public static final long NO_TRIP = 0;

    public static long scopeOf(Long tripId) {
        return tripId == null ? NO_TRIP : tripId;
    }
}
