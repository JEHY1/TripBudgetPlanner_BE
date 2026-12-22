package com.ssafy.planner.dto;

/** `GET /trip-sharing`. `maxMembers`는 만든 사람을 포함한 인원이다. */
public record TripSharingStatusResponse(Status status, int maxMembers, int invitationValidDays) {
    public enum Status {
        AVAILABLE,
        UNAVAILABLE
    }
}
