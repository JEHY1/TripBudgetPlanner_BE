package com.ssafy.planner.model;

import java.time.Instant;

/**
 * 발송할 delivery 한 건과 그 알림. 구독이 이미 지워졌으면 {@code subscriptionId}와 암호문이 null이다.
 */
public record PushDeliveryTarget(
        long deliveryId,
        long userId,
        int attemptCount,
        Long subscriptionId,
        byte[] endpointEnc,
        byte[] p256dhEnc,
        byte[] authEnc,
        long notificationId,
        String type,
        Long tripId,
        Long reportId,
        String title,
        String body,
        Instant notificationCreatedAt) {
}
