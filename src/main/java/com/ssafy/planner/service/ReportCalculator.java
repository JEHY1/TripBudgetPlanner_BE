package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.dto.ReportSummaryResponse.CategoryTotal;
import com.ssafy.planner.dto.ReportSummaryResponse.DayTotal;
import com.ssafy.planner.dto.ReportSummaryResponse.PlaceTotal;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ReportRepository;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 소비 원장으로 `ReportSummary`를 계산한다(contract-alignment H1, H2, 결정 D7). */
@Component
public class ReportCalculator {
    /** 공통 비용 행의 표시 이름. openapi는 `name`을 문자열로만 정의한다. */
    static final Map<String, String> COMMON_COST_NAMES = Map.of(
            "transport", "교통",
            "lodging", "숙박",
            "etc", "기타");

    private final ReportRepository repository;

    ReportCalculator(ReportRepository repository) {
        this.repository = repository;
    }

    public ReportSummaryResponse summarize(TripRecord trip, LocalDate asOf) {
        long tripId = trip.id();
        List<CategoryTotal> byCategory = categoryRows(repository.categoryTotals(tripId, null));
        List<CategoryTotal> todayByCategory = categoryRows(repository.categoryTotals(tripId, asOf));
        long spentTotal = byCategory.stream().mapToLong(CategoryTotal::amount).sum();
        ReportSummaryResponse.Today today = new ReportSummaryResponse.Today(
                asOf,
                todayByCategory.stream().mapToLong(CategoryTotal::amount).sum(),
                todayByCategory.stream().mapToLong(CategoryTotal::count).sum(),
                todayByCategory);

        int remainingDays = remainingDays(trip.startDate(), trip.endDate(), asOf);
        Long budget = trip.budget();
        Long recommended = budget == null || remainingDays == 0
                ? null
                : Math.max(budget - spentTotal, 0) / remainingDays;
        return new ReportSummaryResponse(
                asOf,
                "KRW",
                trip.initialBudget(),
                budget,
                spentTotal,
                BudgetMath.remaining(budget, spentTotal),
                BudgetMath.spentRate(budget, spentTotal),
                trip.initialBudget() == null ? null : spentTotal - trip.initialBudget(),
                today,
                byCategory,
                placeRows(repository.placeTotals(tripId)),
                dayRows(trip.startDate(), trip.endDate(), repository.dayTotals(tripId)),
                remainingDays,
                recommended);
    }

    /**
     * `asOf` 하루의 권장액 초과 알림이 비교하는 값(결정 D40). 그날 지출을 빼기 전 예산을 그날 포함 남은 일수로 나눈다.
     * 그날 지출까지 뺀 `dailyRecommendedAmount`와 다르다. 예산 미정이거나 남은 일수가 0이면 null.
     */
    public Long dailyTarget(TripRecord trip, LocalDate asOf) {
        int remainingDays = remainingDays(trip.startDate(), trip.endDate(), asOf);
        if (trip.budget() == null || remainingDays == 0) {
            return null;
        }
        return Math.max(trip.budget() - repository.spentBefore(trip.id(), asOf), 0) / remainingDays;
    }

    /** `asOf`부터 `endDate`까지 양끝 포함 일수. 시작 전이면 여행 전체 일수, 종료 뒤면 0. */
    static int remainingDays(LocalDate startDate, LocalDate endDate, LocalDate asOf) {
        if (asOf.isAfter(endDate)) {
            return 0;
        }
        LocalDate from = asOf.isBefore(startDate) ? startDate : asOf;
        return (int) ChronoUnit.DAYS.between(from, endDate) + 1;
    }

    private static List<CategoryTotal> categoryRows(List<ReportRepository.Total> totals) {
        Map<String, ReportRepository.Total> byKey = new HashMap<>();
        totals.forEach(total -> byKey.put(total.key(), total));
        List<CategoryTotal> rows = new ArrayList<>();
        for (String category : ExpenseService.CATEGORIES) {
            ReportRepository.Total total = byKey.get(category);
            if (total != null && total.count() > 0) {
                rows.add(new CategoryTotal(category, total.amount(), total.count()));
            }
        }
        return rows;
    }

    /** 금액 내림차순. 같은 금액이면 장소 행(id 오름차순), 공통 비용 행(transport, lodging, etc) 순. */
    private static List<PlaceTotal> placeRows(List<ReportRepository.PlaceTotal> totals) {
        Comparator<ReportRepository.PlaceTotal> order = Comparator
                .comparingLong(ReportRepository.PlaceTotal::amount).reversed()
                .thenComparing(total -> total.tripPlaceId() == null ? 1 : 0)
                .thenComparingLong(total -> total.tripPlaceId() == null ? 0 : total.tripPlaceId())
                .thenComparingInt(total -> total.commonCostType() == null
                        ? 0
                        : BudgetMath.COMMON_COST_TYPES.indexOf(total.commonCostType()));
        return totals.stream()
                .sorted(order)
                .map(total -> new PlaceTotal(
                        total.tripPlaceId() == null ? null : Long.toString(total.tripPlaceId()),
                        total.commonCostType(),
                        total.tripPlaceId() == null
                                ? COMMON_COST_NAMES.get(total.commonCostType())
                                : total.name(),
                        total.amount(),
                        total.count()))
                .toList();
    }

    /** 여행 기간의 모든 날짜(빈 날은 0)와, 기간 밖 소비가 있으면 마지막 `outsideTrip` 한 행. */
    private static List<DayTotal> dayRows(
            LocalDate startDate,
            LocalDate endDate,
            List<ReportRepository.DayTotal> totals) {
        Map<LocalDate, ReportRepository.DayTotal> byDate = new HashMap<>();
        long outsideAmount = 0;
        long outsideCount = 0;
        for (ReportRepository.DayTotal total : totals) {
            if (total.date().isBefore(startDate) || total.date().isAfter(endDate)) {
                outsideAmount += total.amount();
                outsideCount += total.count();
            } else {
                byDate.put(total.date(), total);
            }
        }
        List<DayTotal> rows = new ArrayList<>();
        for (LocalDate date = startDate; !date.isAfter(endDate); date = date.plusDays(1)) {
            ReportRepository.DayTotal total = byDate.get(date);
            rows.add(new DayTotal(date, false, total == null ? 0 : total.amount(), total == null ? 0 : total.count()));
        }
        if (outsideCount > 0) {
            rows.add(new DayTotal(null, true, outsideAmount, outsideCount));
        }
        return rows;
    }
}
