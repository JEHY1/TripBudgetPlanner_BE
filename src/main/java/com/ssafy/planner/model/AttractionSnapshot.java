package com.ssafy.planner.model;

import java.time.Instant;import java.time.LocalDate;

public record AttractionSnapshot(long id, String name, String address, String imageUrl, boolean active) {
}
