package com.ssafy.planner.dto;
import com.ssafy.planner.model.UserResponse;

import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.Size;

public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        UserResponse user) {
    @Override
    public String toString() {
        return "LoginResponse[accessToken=[REDACTED], tokenType=" + tokenType
                + ", expiresIn=" + expiresIn + ", user=" + user + "]";
    }
}
