package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.service.TourApiCallBudget.Purpose;

import java.time.Clock;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** 하루 한도를 용도마다 나눈 몫(결정 D41, D47). */
class TourApiCallBudgetTest {
    private final TourApiProperties properties = new TourApiProperties();
    private final TourApiCallBudget budget = new TourApiCallBudget(null, properties, Clock.systemUTC());

    @Test
    void feeShareLeavesOneFullSyncRunWhetherTheFeatureIsOnOrOff() {
        for (boolean enabled : new boolean[] {false, true}) {
            properties.setFeeEnabled(enabled);
            assertEquals(40, budget.limit(Purpose.FEE));
            assertEquals(800, budget.limit(Purpose.SYNC));
            assertTrue(budget.limit(Purpose.SYNC) >= properties.getMaxCallsPerRun());
        }
    }

    @Test
    void sharesNeverExceedTheTotalAndSyncIsNotStarved() {
        properties.setFeeMaxCallsPerDay(10_000);
        for (int total : new int[] {-1, 0, 10, 100, 170, 500, 1_000, 10_000}) {
            properties.setMaxCallsPerDay(total);
            assertEquals(Math.max(0, total), Arrays.stream(Purpose.values()).mapToInt(budget::limit).sum());
            assertTrue(budget.limit(Purpose.FEE) * 19 <= budget.limit(Purpose.SYNC), "합계 " + total);
        }
    }
}
