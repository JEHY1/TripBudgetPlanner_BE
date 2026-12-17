package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;

public record ReceiptRecord(
        long id,
        long userId,
        long tripId,
        String storageKey,
        String mimeType,
        long fileSize,
        byte[] contentSha256,
        String status,
        String merchantName,
        LocalDate transactionDate,
        String currency,
        Long totalAmount,
        String confidencePayload,
        String ocrErrorCode,
        Long expenseId,
        Instant uploadedAt,
        Instant processedAt,
        Instant confirmedAt,
        Instant imageExpiresAt,
        Instant imageDeletedAt) {
}
