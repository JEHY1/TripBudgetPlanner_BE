package com.ssafy.planner.dto;

import java.time.Instant;

/**
 * openapi `IdempotencyOperation`. 모든 필드는 값이 없어도 null로 응답한다(required + nullable).
 *
 * <p>{@code state}: {@code IN_PROGRESS}, {@code SUCCEEDED}, {@code FAILED}, {@code RESULT_EXPIRED}.
 * {@code replayAvailableUntil}은 같은 키·같은 본문 POST 재전송으로 원 응답을 replay할 수 있는 마지막 시각이며,
 * replay할 수 없으면 null이다.
 */
public record IdempotencyOperationResponse(
        String state,
        String resourceType,
        String resourceId,
        String resourceLocation,
        Instant completedAt,
        Instant replayAvailableUntil) {
}
