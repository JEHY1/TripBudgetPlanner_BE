package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 링크 토큰. 서버는 원문을 저장하거나 기록하지 않는다. */
public record InvitationTokenRequest(@NotBlank @Size(max = 100) String token) {
    @Override
    public String toString() {
        return "InvitationTokenRequest[token=***]";
    }
}
