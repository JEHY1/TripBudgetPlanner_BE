package com.ssafy.planner.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

record RegisterRequest(
        @NotBlank @Size(max = 100) String loginId,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 50) String nickname) {
    @Override
    public String toString() {
        return "RegisterRequest[loginId=" + loginId + ", password=[REDACTED], nickname=" + nickname + "]";
    }
}

record LoginRequest(
        @NotBlank @Size(max = 100) String loginId,
        @NotBlank @Size(max = 256) String password) {
    @Override
    public String toString() {
        return "LoginRequest[loginId=" + loginId + ", password=[REDACTED]]";
    }
}

record LoginResponse(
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

record AccessTokenResponse(String accessToken, String tokenType, long expiresIn) {
    @Override
    public String toString() {
        return "AccessTokenResponse[accessToken=[REDACTED], tokenType=" + tokenType
                + ", expiresIn=" + expiresIn + "]";
    }
}

record ChangePasswordRequest(
        @NotBlank @Size(max = 256) String currentPassword,
        @NotBlank @Size(min = 8, max = 72) String newPassword) {
    @Override
    public String toString() {
        return "ChangePasswordRequest[currentPassword=[REDACTED], newPassword=[REDACTED]]";
    }
}

record UpdateProfileRequest(@NotBlank @Size(max = 50) String nickname) {
}
