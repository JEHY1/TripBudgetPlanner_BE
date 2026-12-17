package com.ssafy.planner.model;

import java.time.Instant;

public record LoginOutcome(
        UserResponse user,
        String accessToken,
        String refreshToken,
        long expiresInSeconds,
        long retryAfterSeconds) {
    public static LoginOutcome rejected() {
        return new LoginOutcome(null, null, null, 0, 0);
    }

    public static LoginOutcome limited(long retryAfterSeconds) {
        return new LoginOutcome(null, null, null, 0, retryAfterSeconds);
    }

    public boolean succeeded() {
        return accessToken != null;
    }

    public boolean rateLimited() {
        return retryAfterSeconds > 0;
    }

    @Override
    public String toString() {
        return "LoginOutcome[succeeded=" + succeeded() + ", rateLimited=" + rateLimited()
                + ", accessToken=[REDACTED], refreshToken=[REDACTED]]";
    }
}
