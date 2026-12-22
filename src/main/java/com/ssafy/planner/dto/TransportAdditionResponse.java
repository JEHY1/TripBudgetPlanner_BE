package com.ssafy.planner.dto;

import com.ssafy.planner.model.TransportMode;

import java.util.List;

/** 이번에 더한 교통비와 바뀐 예산. */
public record TransportAdditionResponse(long addedAmount, List<Item> items, BudgetSummaryResponse budget) {
    public record Item(TransportMode mode, TransportAdditionRequest.Source source, long amount) {
    }
}
