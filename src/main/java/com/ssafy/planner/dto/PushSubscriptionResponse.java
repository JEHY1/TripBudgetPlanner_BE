package com.ssafy.planner.dto;

import java.time.Instant;

/** openapi `PushSubscription`. endpoint와 키는 응답에 넣지 않는다(계약 6.3). */
public record PushSubscriptionResponse(String id, Instant createdAt, Instant expirationTime) {
}
