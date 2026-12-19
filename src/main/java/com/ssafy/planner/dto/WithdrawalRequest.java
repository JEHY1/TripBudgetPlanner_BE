package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record WithdrawalRequest(@NotBlank @Size(max = 256) String currentPassword) {
    @Override
    public String toString() {
        return "WithdrawalRequest[currentPassword=[REDACTED]]";
    }
}
