package com.ssafy.planner.dto;

import java.time.Instant;
import java.time.LocalDate;
import tools.jackson.databind.JsonNode;

/** openapi `Report`. `numericSnapshot`은 저장된 `ReportSummary` JSON을 그대로 돌려준다. */
public record ReportResponse(
        String id,
        String kind,
        LocalDate reportDate,
        long sourceVersion,
        JsonNode numericSnapshot,
        Instant generatedAt) {
}
