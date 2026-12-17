package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.Size;

public record AccessTokenResponse(String accessToken, String tokenType, long expiresIn) {
    @Override
    public String toString() {
        return "AccessTokenResponse[accessToken=[REDACTED], tokenType=" + tokenType
                + ", expiresIn=" + expiresIn + "]";
    }
}
