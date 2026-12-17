package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ReportCalculatorTest {
    private static final LocalDate START = LocalDate.of(2026, 12, 20);
    private static final LocalDate END = LocalDate.of(2026, 12, 23);

    @Test
    void remainingDaysIncludesAsOfAndIsClampedToTripPeriod() {
        assertEquals(4, ReportCalculator.remainingDays(START, END, START.minusDays(3)));
        assertEquals(4, ReportCalculator.remainingDays(START, END, START));
        assertEquals(2, ReportCalculator.remainingDays(START, END, END.minusDays(1)));
        assertEquals(1, ReportCalculator.remainingDays(START, END, END));
        assertEquals(0, ReportCalculator.remainingDays(START, END, END.plusDays(1)));
    }

    @Test
    void spentRateIsRoundedRatioAndNullForMissingOrZeroBudget() {
        assertEquals(0.3333, BudgetMath.spentRate(3L, 1));
        assertEquals(1.25, BudgetMath.spentRate(100L, 125));
        assertEquals(null, BudgetMath.spentRate(0L, 10));
        assertEquals(null, BudgetMath.spentRate(null, 10));
    }
}
