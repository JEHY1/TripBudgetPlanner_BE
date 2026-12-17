package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;

/** openapi `ExpenseCreate`. 키 누락과 null을 구분하려고 JsonNode로 받는다. */
public record ExpenseCreateRequest(
        JsonNode tripPlaceId,
        JsonNode category,
        JsonNode amount,
        JsonNode spentOn,
        JsonNode memo) {
}
