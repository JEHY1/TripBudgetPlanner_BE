package com.ssafy.planner.trip;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

record RegionResponse(String id, String code, String name, String parentId) {
}

record TripCreateRequest(
        @NotBlank @Size(max = 100) String name,
        JsonNode regionId,
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        Long budget,
        JsonNode initialBudget) {
}

record TripUpdateRequest(
        JsonNode name,
        JsonNode regionId,
        JsonNode startDate,
        JsonNode endDate,
        JsonNode budget) {
}

record TripResponse(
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

record TripPageResponse(List<TripResponse> items, int page, int size, long totalElements, int totalPages) {
}

record TripPlaceAddRequest(@NotNull JsonNode attractionId) {
}

record TripPlaceUpdateRequest(JsonNode visitedOn, Integer sortOrder) {
}

record TripPlaceResponse(
        String id,
        String attractionId,
        String name,
        String address,
        String imageUrl,
        Long plannedCost,
        LocalDate visitedOn,
        int sortOrder,
        java.time.Instant removedAt) {
}
