package com.ssafy.planner.dto;

/** 영수증 확정 201 응답 `{ receipt, expense }`. */
public record ReceiptConfirmResponse(ReceiptResponse receipt, ExpenseResponse expense) {
}
