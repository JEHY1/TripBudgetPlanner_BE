package com.ssafy.planner.model;

import java.time.Instant;

public record RefreshOutcome(IssuedAccessToken accessToken, String refreshToken) {
    public static RefreshOutcome rejected() {
        return new RefreshOutcome(null, null);
    }

    public boolean succeeded() {
        return accessToken != null;
    }

    @Override
    public String toString() {
        return "RefreshOutcome[succeeded=" + succeeded()
                + ", accessToken=[REDACTED], refreshToken=[REDACTED]]";
    }
}
