package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** openapi `Receipt`. */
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
        boolean possibleDuplicate) {
}
