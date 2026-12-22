package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.NotNull;import jakarta.validation.constraints.Size;import java.time.LocalDate;import java.util.List;

/** openapi `Trip`. {@code myRole}, {@code owner}, {@code memberCount}는 여행 함께 쓰기(결정 D48). */
public record TripResponse(
        String id,
        String name,
        String regionId,
        LocalDate startDate,
        LocalDate endDate,
        Long budget,
        Long initialBudget,
        String status,
        java.time.Instant completedAt,
        long version,
        String myRole,
        PersonResponse owner,
        int memberCount) {
}
