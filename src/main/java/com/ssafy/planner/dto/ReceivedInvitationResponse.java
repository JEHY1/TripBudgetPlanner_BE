package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 초대받은 사람이 보는 초대, 링크 미리보기. 금액, 지출, 멤버는 주지 않는다. 여행이 삭제됐거나 미리보기에서 대기 중이 아니면
 * {@code trip}과 {@code inviter}는 null이다. 초대한 사람이 탈퇴했으면 {@code inviter.nickname}이 null이다.
 */
public record ReceivedInvitationResponse(String id, String status, Instant expiresAt, Trip trip, Inviter inviter) {
    public record Trip(String name, LocalDate startDate, LocalDate endDate) {
    }

    public record Inviter(String nickname) {
    }
}
