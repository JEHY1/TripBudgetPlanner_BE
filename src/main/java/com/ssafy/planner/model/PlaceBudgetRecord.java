package com.ssafy.planner.model;

public record PlaceBudgetRecord(
        long tripPlaceId,
        String name,
        Long plannedCost,
        Long initialPlannedCost,
        boolean includedInInitialPlan,
        long spent) {
}
