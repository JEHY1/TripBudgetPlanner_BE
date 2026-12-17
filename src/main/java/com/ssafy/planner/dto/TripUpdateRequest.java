package com.ssafy.planner.dto;

import com.fasterxml.jackson.databind.JsonNode;import jakarta.validation.constraints.NotBlank;import jakarta.validation.constraints.NotNull;import jakarta.validation.constraints.Size;import java.time.LocalDate;import java.util.List;

public record TripUpdateRequest(
        JsonNode name,
        JsonNode regionId,
        JsonNode startDate,
        JsonNode endDate,
        JsonNode budget) {
}
