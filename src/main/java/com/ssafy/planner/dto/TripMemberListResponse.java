package com.ssafy.planner.dto;

import java.util.List;

/** `GET /trips/{tripId}/members`. {@code pendingInvitationCount}는 만든 사람에게만 숫자이고 멤버에게는 null이다. */
public record TripMemberListResponse(List<TripMemberResponse> items, int maxMembers, Integer pendingInvitationCount) {
}
