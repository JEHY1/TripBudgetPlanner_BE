package com.ssafy.planner.model;

import java.time.Instant;

/** 구독 메타데이터. endpoint와 키 원문은 담지 않는다. */
public record PushSubscriptionRecord(long id, long userId, Instant createdAt, Instant expiresAt) {
}
