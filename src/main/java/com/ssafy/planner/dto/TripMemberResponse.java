package com.ssafy.planner.dto;

import java.time.Instant;

/** `GET /trips/{tripId}/members`의 한 사람. 만든 사람의 {@code joinedAt}은 여행을 만든 시각이다. */
public record TripMemberResponse(
        String userId, String nickname, String loginIdMasked, String role, Instant joinedAt, boolean me) {
}
