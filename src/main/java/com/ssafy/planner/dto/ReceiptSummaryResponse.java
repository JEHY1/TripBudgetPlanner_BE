package com.ssafy.planner.dto;

import java.time.Instant;

/** openapi `ReceiptSummary`(업로드·재시도 202 응답). */
public record ReceiptSummaryResponse(String id, String tripId, String status, Instant uploadedAt, int pollAfterSeconds) {
}
