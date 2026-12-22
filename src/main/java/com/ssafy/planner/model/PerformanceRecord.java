package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;

/** `performances` 한 행. {@code priceState}가 null이면 요금 안내를 아직 받지 않았다. */
public record PerformanceRecord(
        long id,
        String externalId,
        String name,
        String venueName,
        Long regionId,
        String sigunguName,
        String genreName,
        LocalDate startDate,
        LocalDate endDate,
        String priceText,
        String priceState,
        Long sortAmount,
        String linkUrl,
        Instant detailCheckedAt,
        Instant missingSince) {
}
