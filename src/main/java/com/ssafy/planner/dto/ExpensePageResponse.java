package com.ssafy.planner.dto;

import java.util.List;

public record ExpensePageResponse(
        List<ExpenseResponse> items, int page, int size, long totalElements, int totalPages) {
}
