package com.ssafy.planner.dto;

import java.time.LocalDate;

/** openapi `PerformanceDetail`. */
public record PerformanceDetailResponse(
        String id,
        String name,
        String venueName,
        String regionId,
        String sigunguName,
        String genreName,
        LocalDate startDate,
        LocalDate endDate,
        Status status,
        FeeResponse fee,
        String linkUrl) {
    public enum Status {
        AVAILABLE,
        ENDED,
        /** 제공처 목록에서 사라진 지 24시간이 넘었다. 취소됐다는 뜻은 아니다. */
        UNCONFIRMED
    }
}
