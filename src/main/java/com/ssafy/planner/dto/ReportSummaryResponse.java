package com.ssafy.planner.dto;

import java.time.LocalDate;
import java.util.List;

/** openapi `ReportSummary`. 저장 리포트의 `numericSnapshot`도 같은 구조다. */
public record ReportSummaryResponse(
        LocalDate asOf,
        String currency,
        Long initialBudget,
        Long currentBudget,
        long spentTotal,
        Long remaining,
        Double spentRate,
        Long initialBudgetDiff,
        Today today,
        List<CategoryTotal> byCategory,
        List<PlaceTotal> byPlace,
        List<DayTotal> byDay,
        int remainingDays,
        Long dailyRecommendedAmount) {

    public record Today(LocalDate date, long amount, long count, List<CategoryTotal> byCategory) {
    }

    public record CategoryTotal(String category, long amount, long count) {
    }

    public record PlaceTotal(String tripPlaceId, String commonCostType, String name, long amount, long count) {
    }

    public record DayTotal(LocalDate date, boolean outsideTrip, long amount, long count) {
    }
}
