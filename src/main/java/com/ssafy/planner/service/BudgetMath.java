package com.ssafy.planner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 예산·리포트 공통 계산식(contract-alignment E4). */
public final class BudgetMath {
    public static final java.util.List<String> COMMON_COST_TYPES = java.util.List.of("transport", "lodging", "etc");

    private BudgetMath() {
    }

    /** `budget - spent`. 예산이 null이면 null, 초과면 음수. */
    public static Long remaining(Long budget, long spent) {
        return budget == null ? null : budget - spent;
    }

    /** `spent / budget`를 소수 4자리 반올림한 비율. 예산이 null이거나 0이면 null. */
    public static Double spentRate(Long budget, long spent) {
        if (budget == null || budget == 0) {
            return null;
        }
        return BigDecimal.valueOf(spent)
                .divide(BigDecimal.valueOf(budget), 4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /** 장소 없는 소비의 공통 비용 귀속(contract-alignment E3). */
    public static String commonCostTypeOf(String category) {
        return switch (category) {
            case "lodging" -> "lodging";
            case "transport" -> "transport";
            default -> "etc";
        };
    }
}
