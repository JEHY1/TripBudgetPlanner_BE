package com.ssafy.planner.dto;

import java.time.LocalDate;

/** openapi `ChatPlaceCard`. reason 말고는 모두 관광지 카탈로그의 값이다. */
public record ChatPlaceCardResponse(
        String attractionId,
        String name,
        String typeId,
        String typeName,
        String regionId,
        String regionName,
        String address,
        String imageUrl,
        LocalDate eventStartDate,
        LocalDate eventEndDate,
        String eventStatus,
        String reason) {
}
