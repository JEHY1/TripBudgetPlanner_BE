package com.ssafy.planner.model;

import java.time.LocalDate;

/** 챗봇이 추천할 수 있는 활성 장소. contentType은 TourAPI 관광타입(15가 축제)이다. */
public record ChatPlaceRecord(
        long id,
        String name,
        String contentType,
        Long typeId,
        String typeName,
        long regionId,
        String regionCode,
        String regionName,
        String address,
        String imageUrl,
        LocalDate eventStartDate,
        LocalDate eventEndDate,
        Double latitude,
        Double longitude) {
    public static final String FESTIVAL = "15";

    public boolean isFestival() {
        return FESTIVAL.equals(contentType);
    }

    /** 시작일과 종료일을 모두 알아야 기간을 안다고 본다. */
    public boolean hasKnownPeriod() {
        return eventStartDate != null && eventEndDate != null;
    }
}
