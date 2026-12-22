package com.ssafy.planner.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * 보낸 초대(만든 사람이 보는 것). {@code token}은 링크를 만든 응답(같은 키로 다시 보낸 응답 포함)에만 있고 목록에는 없다.
 * 링크 초대의 {@code invitee}는 null이다.
 */
public record InvitationResponse(
        String id,
        String channel,
        String status,
        Invitee invitee,
        @JsonInclude(JsonInclude.Include.NON_NULL) String token,
        Instant createdAt,
        Instant expiresAt) {

    public record Invitee(String nickname, String loginIdMasked) {
    }
}
