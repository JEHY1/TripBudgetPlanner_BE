package com.ssafy.planner.dto;

import java.time.Instant;
import java.util.List;

/** openapi `BudgetSummary`. */
public record BudgetSummaryResponse(
        Long budget,
        Long initialBudget,
        long spent,
        Long remaining,
        Double spentRate,
        long allocated,
        Long unallocated,
        Long initialAllocated,
        Instant initialPlanFrozenAt,
        List<PlaceBudgetRow> places,
        List<CommonCostRow> commonCosts,
        long version) {

    public record PlaceBudgetRow(
            String tripPlaceId,
            String name,
            Long plannedCost,
            Long initialPlannedCost,
            boolean includedInInitialPlan,
            long spent) {
    }

    public record CommonCostRow(String costType, Long plannedCost, Long initialPlannedCost, long spent) {
    }
}
