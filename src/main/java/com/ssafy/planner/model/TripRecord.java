package com.ssafy.planner.model;

import java.time.Instant;import java.time.LocalDate;

public record TripRecord(
        long id,
        long userId,
        Long regionId,
        String name,
        LocalDate startDate,
        LocalDate endDate,
        Long budget,
        Long initialBudget,
        Instant initialPlanFrozenAt,
        Instant completedAt,
        long version) {
}
