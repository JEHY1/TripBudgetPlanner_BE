package com.ssafy.planner.service;

import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripRepository;

import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * 여행과 하위 리소스(장소·예산·소비·리포트·영수증)가 공통으로 쓰는 접근 권한·버전·완료 검사.
 *
 * <p>TRIP-9 정책(결정 D48로 바뀜): 여행을 만든 사람도 멤버도 아닌 사용자의 여행, 소프트 삭제된 여행, 존재하지 않는 여행은
 * 구분하지 않고 모두 {@code 404 RESOURCE_NOT_FOUND}로 응답한다. 멤버지만 {@link TripPermission}이 모자라면
 * {@code 403 TRIP_PERMISSION_DENIED}다. 모든 진입점은 필요한 권한을 호출자가 명시한다.
 * 하위 리소스는 이 클래스로 접근을 확인한 뒤 반드시 같은 {@code tripId}로 범위를 좁혀 조회한다.
 * 호출자는 트랜잭션 안에서 사용한다.
 */
@Component
public class TripAccess {
    private final TripRepository repository;
    private final TripLifecycleService lifecycleService;

    TripAccess(TripRepository repository, TripLifecycleService lifecycleService) {
        this.repository = repository;
        this.lifecycleService = lifecycleService;
    }

    public LocalDate today() {
        return lifecycleService.today();
    }

    /** 조회용. 시작한 여행의 최초 계획이 아직 고정되지 않았으면 먼저 고정한다. */
    public TripRecord read(long userId, long tripId, TripPermission permission) {
        TripRecord trip = find(userId, tripId, false, permission);
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, false, permission);
        }
        return trip;
    }

    /** 버전 없는 쓰기용(소비 생성 등). 여행 행을 잠그고 완료 여부를 검사한다. */
    public TripRecord lockWritable(long userId, long tripId, TripPermission permission) {
        TripRecord trip = lock(userId, tripId, permission);
        requireNotCompleted(trip);
        return trip;
    }

    /** 여행 행을 잠그고 필요하면 최초 계획을 고정한다. 완료 여부는 검사하지 않는다. */
    public TripRecord lock(long userId, long tripId, TripPermission permission) {
        TripRecord trip = find(userId, tripId, true, permission);
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, true, permission);
        }
        return trip;
    }

    /** trip version을 쓰는 쓰기(예산, 장소 예산). If-Match를 검사하고 완료 여행은 409. */
    public TripRecord lockVersioned(long userId, long tripId, String ifMatch, TripPermission permission) {
        long expectedVersion = RequestValues.parseIfMatch(ifMatch);
        TripRecord trip = find(userId, tripId, true, permission);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, true, permission);
            if (trip.version() != expectedVersion) {
                throw ApiException.preconditionFailed();
            }
        }
        requireNotCompleted(trip);
        return trip;
    }

    public TripRecord reload(long userId, long tripId, TripPermission permission) {
        return find(userId, tripId, false, permission);
    }

    /** 최초 계획 고정 없이 접근할 수 있는 활성 여행만 조회한다. 아니면 404, 권한이 모자라면 403. */
    public TripRecord require(long userId, long tripId, TripPermission permission) {
        return find(userId, tripId, false, permission);
    }

    /** 최초 계획 고정 없이 접근할 수 있는 활성 여행 행을 잠근다. 아니면 404, 권한이 모자라면 403. */
    public TripRecord lockOnly(long userId, long tripId, TripPermission permission) {
        return find(userId, tripId, true, permission);
    }

    /** 여행을 만든 사람인지. 접근 검사를 통과한 여행에만 쓴다. */
    public static boolean isOwner(TripRecord trip, long userId) {
        return trip.userId() == userId;
    }

    /** 만든 사람이거나 그 리소스를 만든 사람(영수증을 올린 사람 등)이 아니면 403. */
    public static void requireOwnerOrCreator(TripRecord trip, long userId, long creatorId) {
        if (!isOwner(trip, userId) && creatorId != userId) {
            throw ApiException.forbidden("TRIP_PERMISSION_DENIED", "올린 사람이나 여행을 만든 사람만 할 수 있습니다.");
        }
    }

    public static void requireNotCompleted(TripRecord trip) {
        if (trip.completedAt() != null) {
            throw ApiException.tripCompleted();
        }
    }

    private boolean needsFreeze(TripRecord trip) {
        return trip.initialPlanFrozenAt() == null && !trip.startDate().isAfter(today());
    }

    private TripRecord find(long userId, long tripId, boolean lock, TripPermission permission) {
        java.util.Objects.requireNonNull(permission, "permission");
        if (tripId < 1) {
            throw ApiException.notFound();
        }
        TripRecord trip = (lock
                        ? repository.lockAccessibleTrip(tripId, userId)
                        : repository.findAccessibleTrip(tripId, userId))
                .orElseThrow(ApiException::notFound);
        if (permission == TripPermission.OWNER && !isOwner(trip, userId)) {
            throw ApiException.tripPermissionDenied();
        }
        return trip;
    }
}
