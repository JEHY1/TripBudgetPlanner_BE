package com.ssafy.planner.dto;

import java.time.LocalDate;
import java.util.List;

/** openapi `PlaceFees`. */
public record PlaceFeesResponse(LocalDate from, LocalDate to, Integer retryAfterSeconds, List<Item> items) {
    public enum Availability {
        AVAILABLE,
        OUTSIDE_PERIOD,
        /** 기간을 모르는 축제. */
        DATES_UNKNOWN,
        /** 제공처 목록에서 사라졌다. 취소됐다는 뜻은 아니다. */
        UNCONFIRMED
    }

    public record Item(
            String tripPlaceId,
            String attractionId,
            String performanceId,
            String name,
            LocalDate startDate,
            LocalDate endDate,
            Availability availability,
            AttractionFeeResponse.FeeState feeState,
            FeeResponse fee) {
    }
}
