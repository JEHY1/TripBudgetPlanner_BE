package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;

/** openapi `Expense`. `placeName`은 생성·수정 시 저장한 장소 이름 스냅샷(장소 없는 소비는 null). */
public record ExpenseResponse(
        String id,
        String tripId,
        String tripPlaceId,
        String placeName,
        String receiptId,
        String category,
        long amount,
        LocalDate spentOn,
        String memo,
        Instant createdAt,
        Instant updatedAt,
        long version) {
}
