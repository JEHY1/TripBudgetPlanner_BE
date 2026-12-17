package com.ssafy.planner.dto;

import java.util.List;

/** openapi `ReceiptPage`. `nextCursor`가 null이면 마지막 페이지. */
public record ReceiptPageResponse(List<ReceiptResponse> items, String nextCursor) {
}
