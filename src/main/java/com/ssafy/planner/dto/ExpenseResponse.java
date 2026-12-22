package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * openapi `Expense`. `placeName`은 생성·수정 시 저장한 장소 이름 스냅샷(장소 없는 소비는 null).
 * `merchantName`은 영수증 확정 때 저장한 상호 스냅샷(영수증 없이 만든 소비는 null).
 * `recordedBy`는 기록한 사람(결정 D48). 낸 사람이 아니다.
 */
public record ExpenseResponse(
        String id,
        String tripId,
        String tripPlaceId,
        String placeName,
        String merchantName,
        String receiptId,
        String category,
        long amount,
        LocalDate spentOn,
        String memo,
        Instant createdAt,
        Instant updatedAt,
        long version,
        PersonResponse recordedBy) {
}
