package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;

/** openapi `ReceiptConfirm`. 키 누락과 null을 구분하려고 JsonNode로 받는다. */
public record ReceiptConfirmRequest(
        JsonNode amount,
        JsonNode spentOn,
        JsonNode category,
        JsonNode tripPlaceId,
        JsonNode memo,
        JsonNode merchantName) {
}
