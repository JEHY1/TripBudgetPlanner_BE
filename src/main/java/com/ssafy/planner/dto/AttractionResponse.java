package com.ssafy.planner.dto;

public record AttractionResponse(
        String id,
        String externalContentId,
        String name,
        String description,
        String regionId,
        String typeId,
        String address,
        String imageUrl) {
}
