package com.ssafy.planner.model;

import java.time.Instant;import java.time.LocalDate;

public record RegionRecord(long id, String code, String name, Long parentId) {
}
