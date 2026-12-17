package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;

/** openapi `Expense`. */
public record ExpenseResponse(
        String id,
        String tripId,
        String tripPlaceId,
        String receiptId,
        String category,
        long amount,
        LocalDate spentOn,
        String memo,
        Instant createdAt,
        Instant updatedAt,
        long version) {
}
