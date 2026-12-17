package com.ssafy.planner.service;

import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripRepository;

import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * 여행과 하위 리소스(장소·예산·소비·리포트·영수증)가 공통으로 쓰는 소유권·버전·완료 검사.
 *
 * <p>TRIP-9 정책: 다른 사용자의 여행, 소프트 삭제된 여행, 존재하지 않는 여행은 구분하지 않고
 * 모두 {@code 404 RESOURCE_NOT_FOUND}로 응답한다(403을 쓰지 않아 존재 여부를 드러내지 않는다).
 * 하위 리소스는 이 클래스로 여행 소유권을 확인한 뒤 반드시 같은 {@code tripId}로 범위를 좁혀 조회한다.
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
    public TripRecord read(long userId, long tripId) {
        TripRecord trip = find(userId, tripId, false);
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, false);
        }
        return trip;
    }

    /** 버전 없는 쓰기용(소비 생성 등). 여행 행을 잠그고 완료 여부를 검사한다. */
    public TripRecord lockWritable(long userId, long tripId) {
        TripRecord trip = lock(userId, tripId);
        requireNotCompleted(trip);
        return trip;
    }

    /** 여행 행을 잠그고 필요하면 최초 계획을 고정한다. 완료 여부는 검사하지 않는다. */
    public TripRecord lock(long userId, long tripId) {
        TripRecord trip = find(userId, tripId, true);
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, true);
        }
        return trip;
    }

    /** trip version을 쓰는 쓰기(예산, 장소 예산). If-Match를 검사하고 완료 여행은 409. */
    public TripRecord lockVersioned(long userId, long tripId, String ifMatch) {
        long expectedVersion = RequestValues.parseIfMatch(ifMatch);
        TripRecord trip = find(userId, tripId, true);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        if (needsFreeze(trip)) {
            lifecycleService.reconcile(trip);
            trip = find(userId, tripId, true);
            if (trip.version() != expectedVersion) {
                throw ApiException.preconditionFailed();
            }
        }
        requireNotCompleted(trip);
        return trip;
    }

    public TripRecord reload(long userId, long tripId) {
        return find(userId, tripId, false);
    }

    /** 최초 계획 고정 없이 소유한 활성 여행만 조회한다. 아니면 404. */
    public TripRecord requireOwned(long userId, long tripId) {
        return find(userId, tripId, false);
    }

    /** 최초 계획 고정 없이 소유한 활성 여행 행을 잠근다. 아니면 404. */
    public TripRecord lockOwned(long userId, long tripId) {
        return find(userId, tripId, true);
    }

    public static void requireNotCompleted(TripRecord trip) {
        if (trip.completedAt() != null) {
            throw ApiException.tripCompleted();
        }
    }

    private boolean needsFreeze(TripRecord trip) {
        return trip.initialPlanFrozenAt() == null && !trip.startDate().isAfter(today());
    }

    private TripRecord find(long userId, long tripId, boolean lock) {
        if (tripId < 1) {
            throw ApiException.notFound();
        }
        return (lock ? repository.lockTrip(tripId, userId) : repository.findTrip(tripId, userId))
                .orElseThrow(ApiException::notFound);
    }
}
