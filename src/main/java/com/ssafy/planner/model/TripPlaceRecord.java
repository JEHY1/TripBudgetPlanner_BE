package com.ssafy.planner.model;

import java.time.Instant;import java.time.LocalDate;

public record TripPlaceRecord(
        long id,
        long tripId,
        Long attractionId,
        Long performanceId,
        String name,
        String address,
        String imageUrl,
        Long plannedCost,
        LocalDate visitedOn,
        int sortOrder,
        Instant removedAt) {
}
