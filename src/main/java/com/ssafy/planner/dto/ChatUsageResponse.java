package com.ssafy.planner.dto;

import java.time.Instant;

/** openapi `ChatUsage`. */
public record ChatUsageResponse(int dailyLimit, int remaining, Instant resetsAt) {
}
