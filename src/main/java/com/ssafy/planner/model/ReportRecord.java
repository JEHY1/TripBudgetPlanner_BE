package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;

public record ReportRecord(
        long id,
        long tripId,
        String kind,
        LocalDate reportDate,
        long sourceVersion,
        String numericSnapshot,
        Instant generatedAt) {
}
