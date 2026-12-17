package com.ssafy.planner.service;

import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripRepository;

import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * 여행 하위 리소스(예산·소비·리포트·영수증)가 공통으로 쓰는 소유권·버전·완료 검사.
 * 소유하지 않았거나 소프트 삭제된 여행은 404로 응답한다. 호출자는 트랜잭션 안에서 사용한다.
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

    public static void requireNotCompleted(TripRecord trip) {
        if (trip.completedAt() != null) {
            throw ApiException.tripCompleted();
        }
    }

    private boolean needsFreeze(TripRecord trip) {
        return trip.initialPlanFrozenAt() == null && !trip.startDate().isAfter(today());
    }

    private TripRecord find(long userId, long tripId, boolean lock) {
        return (lock ? repository.lockTrip(tripId, userId) : repository.findTrip(tripId, userId))
                .orElseThrow(ApiException::notFound);
    }
}
