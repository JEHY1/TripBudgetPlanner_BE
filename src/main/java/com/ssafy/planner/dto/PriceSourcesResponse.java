package com.ssafy.planner.dto;

import com.ssafy.planner.model.TransportMode;

import java.util.List;

/** `GET /price-sources` 응답. 비교하지 않는 수단도 상태와 함께 항상 넣는다. */
public record PriceSourcesResponse(List<Transport> transport, Performance performance) {
    public enum Status {
        AVAILABLE,
        /** 기능을 껐거나 키가 없다. */
        UNAVAILABLE,
        /** 운임을 조회하지 않고 예매 링크와 직접 입력만 준다. */
        LINK_ONLY
    }

    /** 공연 검색(결정 D46). LINK_ONLY는 쓰지 않는다. */
    public record Performance(Status status) {
    }

    public record Transport(
            TransportMode mode, Status status, Integer searchableDays, List<BookingLink> bookingLinks) {
    }

    public record BookingLink(String name, String url) {
    }
}
