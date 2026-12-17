package com.ssafy.planner.trip;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TripLifecycleService {
    private final TripRepository repository;
    private final Clock clock;

    TripLifecycleService(TripRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock);
    }

    Instant now() {
        return clock.instant();
    }

    void reconcile(TripRecord trip) {
        if (trip.initialPlanFrozenAt() == null && !trip.startDate().isAfter(today())) {
            repository.freezeInitialPlan(trip.id(), now(), now());
        }
    }

    void reconcileTrips(List<Long> tripIds) {
        Instant now = now();
        for (Long tripId : tripIds) {
            repository.freezeInitialPlan(tripId, now, now);
        }
    }

    @Transactional
    void freezeStartedPlans() {
        LocalDate today = today();
        Instant now = now();
        List<Long> tripIds = repository.findUnfrozenStartedTripIds(today, null);
        for (Long tripId : tripIds) {
            repository.freezeInitialPlan(tripId, now, now);
        }
    }
}
