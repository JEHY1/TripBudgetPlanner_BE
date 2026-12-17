package com.ssafy.planner.dto;

import com.fasterxml.jackson.databind.JsonNode;import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.NotNull;import jakarta.validation.constraints.Size;import java.time.LocalDate;import java.util.List;

public record TripCreateRequest(
        @NotBlank @Size(max = 100) String name,
        JsonNode regionId,
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        Long budget,
        JsonNode initialBudget) {
}
