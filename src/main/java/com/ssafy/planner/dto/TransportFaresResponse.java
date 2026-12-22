package com.ssafy.planner.dto;

import com.ssafy.planner.model.TransportMode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** `GET /transport-fares` 응답. `REFERENCE`면 요청한 날짜가 아니라 `basisDate`의 운임이다. */
public record TransportFaresResponse(
        TransportMode mode,
        TransportNodeResponse origin,
        TransportNodeResponse destination,
        LocalDate requestedDate,
        State state,
        LocalDate basisDate,
        Freshness freshness,
        Instant fetchedAt,
        boolean incomplete,
        List<Option> options) {
    public enum State { FARES, REFERENCE, NO_RESULT }

    public enum Freshness { FRESH, SAVED }

    public record Option(String gradeName, Long adultFare, List<Departure> departures) {
    }

    /** 한국 시간 오프셋(+09:00)이 붙은 시각. 도착 시각을 모르면 null이다. */
    public record Departure(String departAt, String arriveAt) {
    }
}
