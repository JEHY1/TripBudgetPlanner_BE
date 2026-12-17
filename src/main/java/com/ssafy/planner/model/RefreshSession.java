package com.ssafy.planner.model;

import java.time.Instant;

public record RefreshSession(
        long id,
        long userId,
        byte[] familyId,
        Instant expiresAt,
        Instant revokedAt) {
}
