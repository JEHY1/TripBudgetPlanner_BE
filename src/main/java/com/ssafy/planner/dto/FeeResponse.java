package com.ssafy.planner.dto;

import java.time.Instant;
import java.util.List;

/** openapi `FeeInfo`. 공연과 장소의 요금 안내 원문과 거기서 읽은 금액. */
public record FeeResponse(
        String text,
        PerformanceResponse.PriceState priceState,
        Long sortAmount,
        List<Suggestion> suggestions,
        Long suggestedAmount,
        Instant checkedAt,
        Freshness freshness) {
    public enum Freshness { FRESH, SAVED }

    public record Suggestion(String label, long amount) {
    }
}
