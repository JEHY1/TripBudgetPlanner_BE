package com.ssafy.planner.model;

import java.time.Instant;
import java.util.UUID;

public record RefreshSession(
        long id,
        long userId,
        UUID familyId,
        Instant expiresAt,
        Instant revokedAt) {
}
