package com.ssafy.planner.service;

import com.ssafy.planner.dto.IdempotencyOperationResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripIdempotencyStore.OperationSnapshot;
import com.ssafy.planner.repository.TripRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 멱등 키 상태 조회(`GET /idempotency-operations/{key}`).
 *
 * <p>소유권: 기록은 항상 인증 사용자의 {@code user_id}로만 찾는다. 다른 사용자의 키, 다른 사용자의 여행
 * scope, 없는 키, 보존 기간이 끝나 지워진 키는 모두 같은 {@code 404 IDEMPOTENCY_OPERATION_NOT_FOUND}로
 * 응답해 존재 여부를 드러내지 않는다.
 *
 * <p>rate limit: 인증 사용자당 고정 창(기본 1분에 60회)으로 센다. 키·scope·응답 결과와 관계없이 DB를 조회하는
 * 모든 요청(키 형식 400·404 포함, scope 형식 400은 DB 조회 전에 거부되므로 제외)을 세고, 한도를 넘으면 {@code 429 RATE_LIMITED}와 창이 끝날 때까지의 {@code Retry-After}.
 * 카운터는 DB 버킷이라 인스턴스가 여러 개여도 공유된다.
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
    static final String RATE_LIMIT_SCOPE = "idempotency-lookup:user";

    private final TripIdempotencyStore store;
    private final TripRepository tripRepository;
    private final LoginRateLimiter rateLimiter;
    private final Clock clock;
    private final TransactionTemplate writeTransaction;
    private final TransactionTemplate readTransaction;
    private final int maxRequests;
    private final Duration window;

    IdempotencyOperationService(
            TripIdempotencyStore store,
            TripRepository tripRepository,
            LoginRateLimiter rateLimiter,
            Clock clock,
            PlatformTransactionManager transactionManager,
            @Value("${ssafy.idempotency.lookup-max-requests:60}") int maxRequests,
            @Value("${ssafy.idempotency.lookup-window:PT1M}") Duration window) {
        if (maxRequests < 1 || window.isZero() || window.isNegative()) {
            throw new IllegalStateException("Idempotency lookup rate-limit settings must be positive.");
        }
        this.store = store;
        this.tripRepository = tripRepository;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
        this.maxRequests = maxRequests;
        this.window = window;
    }

    /**
     * 요청 수를 먼저 별도 트랜잭션으로 커밋한 뒤(404·400도 한도에 포함되도록) 읽기 전용 트랜잭션에서 조회한다.
     */
    public IdempotencyOperationResponse lookup(long userId, String rawKey, String operationScope) {
        Long retryAfter = writeTransaction.execute(status -> rateLimiter.consume(
                RATE_LIMIT_SCOPE, Long.toString(userId), maxRequests, window, clock.instant()));
        if (retryAfter != null && retryAfter > 0) {
            throw ApiException.rateLimited(retryAfter, "조회 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }
        return readTransaction.execute(status -> find(userId, rawKey, operationScope));
    }

    private IdempotencyOperationResponse find(long userId, String rawKey, String operationScope) {
        String key = TripIdempotencyStore.normalizeKey(rawKey);
        if (operationScope == null || !operationScope.matches(SCOPE_PATTERN)) {
            // controller에서 이미 검증하지만 서비스 단독 호출에도 같은 규칙을 지킨다.
            throw ApiException.badRequest("VALIDATION_ERROR", "operationScope 형식을 확인해 주세요.");
        }
        requireAuthorizedScope(userId, operationScope);
        OperationSnapshot operation = store.find(userId, operationScope, key).orElseThrow(this::notFound);
        return toResponse(operationScope, operation, clock.instant());
    }

    /** scope의 대상(사용자·여행)에 인증 사용자가 접근할 수 있는지 재검증한다(여행은 만든 사람이나 멤버). 아니면 기록 유무와 관계없이 404. */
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
        if (tripId < 1 || !tripRepository.isAccessibleIncludingDeleted(tripId, userId)) {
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
