package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;

/** openapi `ExpenseUpdate`. 생략한 필드는 null, 명시한 null은 NullNode다. */
public record ExpenseUpdateRequest(
        JsonNode tripPlaceId,
        JsonNode category,
        JsonNode amount,
        JsonNode spentOn,
        JsonNode memo) {
}
