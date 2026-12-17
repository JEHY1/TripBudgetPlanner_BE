package com.ssafy.planner.model;

import java.time.Instant;

public record IssuedAccessToken(String value, long expiresInSeconds) {
    @Override
    public String toString() {
        return "IssuedAccessToken[value=[REDACTED], expiresInSeconds=" + expiresInSeconds + "]";
    }
}
