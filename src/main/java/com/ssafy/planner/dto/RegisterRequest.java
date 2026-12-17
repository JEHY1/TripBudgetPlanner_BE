package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Size(max = 100) String loginId,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 50) String nickname) {
    @Override
    public String toString() {
        return "RegisterRequest[loginId=" + loginId + ", password=[REDACTED], nickname=" + nickname + "]";
    }
}
