package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.NotNull;import jakarta.validation.constraints.Size;import java.time.LocalDate;import java.util.List;

public record TripPlaceResponse(
        String id,
        String attractionId,
        /** 담은 공연의 ID. attractionId와 다른 번호 체계이고 둘 중 하나만 있다. */
        String performanceId,
        String name,
        String address,
        String imageUrl,
        Long plannedCost,
        LocalDate visitedOn,
        int sortOrder,
        java.time.Instant removedAt) {
}
