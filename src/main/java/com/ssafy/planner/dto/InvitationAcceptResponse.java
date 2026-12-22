package com.ssafy.planner.dto;

/** 초대 수락. 이미 만든 사람이거나 멤버면 {@code alreadyMember}가 true다. */
public record InvitationAcceptResponse(String tripId, boolean alreadyMember, TripResponse trip) {
}
