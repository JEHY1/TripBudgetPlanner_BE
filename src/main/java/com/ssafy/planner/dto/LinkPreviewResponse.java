package com.ssafy.planner.dto;

import java.time.Instant;

/**
 * 링크 미리보기(로그인 없이). {@code status}가 PENDING이 아니면(ACCEPTED=이미 사용됨, CANCELLED, EXPIRED) {@code trip}과
 * {@code inviter}는 null이다. 금액, 지출, 멤버는 주지 않는다.
 */
public record LinkPreviewResponse(
        String status,
        Instant expiresAt,
        ReceivedInvitationResponse.Trip trip,
        ReceivedInvitationResponse.Inviter inviter) {
}
