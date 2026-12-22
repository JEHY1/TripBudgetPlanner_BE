package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** openapi `Receipt`. {@code canDelete}는 보는 사람이 올린 사람이거나 여행을 만든 사람일 때 true(결정 D48). */
public record ReceiptResponse(
        String id,
        String tripId,
        String expenseId,
        String status,
        Instant uploadedAt,
        Instant processedAt,
        Instant confirmedAt,
        Instant imageExpiresAt,
        Instant imageDeletedAt,
        String merchantName,
        LocalDate transactionDate,
        String currency,
        Long totalAmount,
        String ocrErrorCode,
        Map<String, Double> confidence,
        boolean possibleDuplicate,
        PersonResponse uploadedBy,
        boolean canDelete) {
}
