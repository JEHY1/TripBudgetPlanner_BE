package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;

public record ExpenseRecord(
        long id,
        long tripId,
        Long tripPlaceId,
        String placeName,
        String merchantName,
        Long receiptId,
        String category,
        long amount,
        LocalDate spentOn,
        String memo,
        Instant createdAt,
        Instant updatedAt,
        long version,
        boolean recordedByTracked,
        Long recordedByUserId,
        String recordedByNickname,
        String recordedByLoginId) {
}
