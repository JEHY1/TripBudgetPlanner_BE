package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;

/** 장소와 저장된 입장료 안내. {@code checkedAt}이 null이면 아직 확인하지 않았다. */
public record AttractionFeeRecord(
        long attractionId,
        String externalId,
        String contentType,
        LocalDate eventStartDate,
        LocalDate eventEndDate,
        boolean active,
        String feeText,
        Instant checkedAt) {
}
