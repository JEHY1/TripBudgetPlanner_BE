package com.ssafy.planner.dto;

import java.util.List;

public record AttractionPageResponse(
        List<AttractionResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
