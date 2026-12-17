package com.ssafy.planner.trip;

import java.time.Instant;
import java.time.LocalDate;

record TripRecord(
        long id,
        long userId,
        Long regionId,
        String name,
        LocalDate startDate,
        LocalDate endDate,
        Long budget,
        Instant initialPlanFrozenAt,
        Instant completedAt,
        long version) {
}

record RegionRecord(long id, String code, String name, Long parentId) {
}

record TripPlaceRecord(
        long id,
        long tripId,
        Long attractionId,
        String name,
        String address,
        String imageUrl,
        Long plannedCost,
        LocalDate visitedOn,
        int sortOrder,
        Instant removedAt) {
}

record AttractionSnapshot(long id, String name, String address, String imageUrl, boolean active) {
}
