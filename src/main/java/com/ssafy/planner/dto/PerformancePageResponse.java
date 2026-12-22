package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** openapi `PerformancePage`. */
public record PerformancePageResponse(
        List<PerformanceResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        long unknownCount,
        long uncheckedCount,
        LocalDate collectedThrough,
        Instant collectedAt,
        Coverage coverage) {
    public enum Coverage {
        /** 제공처에 등록된 공연만 있다. 모든 공연이 아니다. */
        PARTIAL
    }
}
