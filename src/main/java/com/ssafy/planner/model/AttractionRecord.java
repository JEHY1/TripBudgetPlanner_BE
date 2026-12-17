package com.ssafy.planner.model;

public record AttractionRecord(
        long id,
        String externalContentId,
        String name,
        String description,
        long regionId,
        Long typeId,
        String address,
        String imageUrl) {
}
