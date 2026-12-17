package com.ssafy.planner.service;

import com.ssafy.planner.dto.IdempotencyOperationResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripIdempotencyStore.OperationSnapshot;
import com.ssafy.planner.repository.TripRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 멱등 키 상태 조회(`GET /idempotency-operations/{key}`).
 *
 * <p>소유권: 기록은 항상 인증 사용자의 {@code user_id}로만 찾는다. 다른 사용자의 키, 다른 사용자의 여행
 * scope, 없는 키, 보존 기간이 끝나 지워진 키는 모두 같은 {@code 404 IDEMPOTENCY_OPERATION_NOT_FOUND}로
 * 응답해 존재 여부를 드러내지 않는다.
 */
@Service
public class IdempotencyOperationService {
    /** controller의 Bean Validation과 같은 허용 목록(계약 문서 7.1 정규 scope). */
    public static final String SCOPE_PATTERN =
            "^(trip\\.create:user:[1-9][0-9]{0,18}"
                    + "|(trip\\.place\\.add|expense\\.create|receipt\\.upload):trip:[1-9][0-9]{0,18}"
                    + "|receipt\\.(ocr\\.retry|confirm):trip:[1-9][0-9]{0,18}:receipt:[1-9][0-9]{0,18})$";
    private static final Pattern USER_SCOPE = Pattern.compile("^trip\\.create:user:([0-9]+)$");
    private static final Pattern TRIP_SCOPE = Pattern.compile(":trip:([0-9]+)(?::|$)");

    private final TripIdempotencyStore store;
    private final TripRepository tripRepository;
    private final Clock clock;

    IdempotencyOperationService(TripIdempotencyStore store, TripRepository tripRepository, Clock clock) {
        this.store = store;
        this.tripRepository = tripRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public IdempotencyOperationResponse lookup(long userId, String rawKey, String operationScope) {
        String key = TripIdempotencyStore.normalizeKey(rawKey);
        if (operationScope == null || !operationScope.matches(SCOPE_PATTERN)) {
            // controller에서 이미 검증하지만 서비스 단독 호출에도 같은 규칙을 지킨다.
            throw ApiException.badRequest("VALIDATION_ERROR", "operationScope 형식을 확인해 주세요.");
        }
        requireAuthorizedScope(userId, operationScope);
        OperationSnapshot operation = store.find(userId, operationScope, key).orElseThrow(this::notFound);
        return toResponse(operationScope, operation, clock.instant());
    }

    /** scope의 대상(사용자·여행)이 인증 사용자 것인지 재검증한다. 아니면 기록 유무와 관계없이 404. */
    private void requireAuthorizedScope(long userId, String scope) {
        Matcher user = USER_SCOPE.matcher(scope);
        if (user.matches()) {
            if (!user.group(1).equals(Long.toString(userId))) {
                throw notFound();
            }
            return;
        }
        Matcher trip = TRIP_SCOPE.matcher(scope);
        long tripId;
        try {
            tripId = trip.find() ? Long.parseLong(trip.group(1)) : -1;
        } catch (NumberFormatException exception) {
            throw notFound();
        }
        // 삭제한 여행의 작업 결과도 tombstone 기간 동안 확인할 수 있도록 소프트 삭제된 여행을 포함한다.
        if (tripId < 1 || !tripRepository.isOwnedIncludingDeleted(tripId, userId)) {
            throw notFound();
        }
    }

    private static IdempotencyOperationResponse toResponse(String scope, OperationSnapshot operation, Instant now) {
        String resourceLocation =
                TripIdempotencyStore.resourceLocation(scope, operation.resourceType(), operation.resourceId());
        boolean replayable = operation.replayAvailable(now);
        String state = switch (operation.state()) {
            case "IN_PROGRESS" -> "IN_PROGRESS";
            case "SUCCEEDED" -> replayable ? "SUCCEEDED" : "RESULT_EXPIRED";
            default -> "FAILED";
        };
        if ("IN_PROGRESS".equals(state)) {
            return new IdempotencyOperationResponse(state, null, null, null, null, null);
        }
        return new IdempotencyOperationResponse(
                state,
                operation.resourceType(),
                operation.resourceId(),
                resourceLocation,
                operation.completedAt(),
                replayable ? operation.responseExpiresAt() : null);
    }

    private ApiException notFound() {
        return ApiException.idempotencyOperationNotFound();
    }
}
