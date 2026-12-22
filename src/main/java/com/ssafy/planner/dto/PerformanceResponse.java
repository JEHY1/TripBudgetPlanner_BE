package com.ssafy.planner.dto;

import java.time.LocalDate;

/** openapi `Performance`. */
public record PerformanceResponse(
        String id,
        String name,
        String venueName,
        String regionId,
        String sigunguName,
        String genreName,
        LocalDate startDate,
        LocalDate endDate,
        PriceState priceState,
        Long sortAmount) {
    public enum PriceState {
        FREE,
        PAID,
        /** 안내 글에서 금액을 읽지 못했다. 무료가 아니다. */
        UNKNOWN,
        /** 안내 글을 아직 받지 않았다. */
        UNCHECKED
    }
}
