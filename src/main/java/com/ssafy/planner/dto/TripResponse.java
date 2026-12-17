package com.ssafy.planner.dto;

import com.fasterxml.jackson.databind.JsonNode;import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.NotNull;import jakarta.validation.constraints.Size;import java.time.LocalDate;import java.util.List;

public record TripResponse(
        String id,
        String name,
        String regionId,
        LocalDate startDate,
        LocalDate endDate,
        Long budget,
        String status,
        java.time.Instant completedAt,
        long version) {
}
