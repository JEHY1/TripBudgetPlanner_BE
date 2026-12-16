package com.ssafy.planner.auth;

import java.time.Instant;

record UserAccount(long id, String loginId, String passwordHash, String nickname) {
    UserResponse response() {
        return new UserResponse(Long.toString(id), loginId, nickname);
    }

    @Override
    public String toString() {
        return "UserAccount[id=" + id + ", loginId=" + loginId + ", passwordHash=[REDACTED], nickname="
                + nickname + "]";
    }
}

record UserResponse(String id, String loginId, String nickname) {
}

record AuthPrincipal(long userId) {
}

record RefreshSession(
        long id,
        long userId,
        byte[] familyId,
        Instant expiresAt,
        Instant revokedAt) {
}

record IssuedAccessToken(String value, long expiresInSeconds) {
    @Override
    public String toString() {
        return "IssuedAccessToken[value=[REDACTED], expiresInSeconds=" + expiresInSeconds + "]";
    }
}

record LoginOutcome(
        UserResponse user,
        String accessToken,
        String refreshToken,
        long expiresInSeconds,
        long retryAfterSeconds) {
    static LoginOutcome rejected() {
        return new LoginOutcome(null, null, null, 0, 0);
    }

    static LoginOutcome limited(long retryAfterSeconds) {
        return new LoginOutcome(null, null, null, 0, retryAfterSeconds);
    }

    boolean succeeded() {
        return accessToken != null;
    }

    boolean rateLimited() {
        return retryAfterSeconds > 0;
    }

    @Override
    public String toString() {
        return "LoginOutcome[succeeded=" + succeeded() + ", rateLimited=" + rateLimited()
                + ", accessToken=[REDACTED], refreshToken=[REDACTED]]";
    }
}

record RefreshOutcome(IssuedAccessToken accessToken, String refreshToken) {
    static RefreshOutcome rejected() {
        return new RefreshOutcome(null, null);
    }

    boolean succeeded() {
        return accessToken != null;
    }

    @Override
    public String toString() {
        return "RefreshOutcome[succeeded=" + succeeded()
                + ", accessToken=[REDACTED], refreshToken=[REDACTED]]";
    }
}
