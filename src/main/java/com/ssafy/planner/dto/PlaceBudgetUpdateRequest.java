package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;

/** `PUT /trips/{tripId}/places/{tripPlaceId}/budget` 요청. 키 누락과 null을 구분한다. */
public record PlaceBudgetUpdateRequest(JsonNode plannedCost) {
}
