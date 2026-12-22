package com.ssafy.planner.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 지점 코드 한 쌍의 하루 운행. 편이 없으면 trips가 비어 있다. */
public record TransportFareRecord(
        long originNodeId,
        long destinationNodeId,
        LocalDate serviceDate,
        List<TransportTrip> trips,
        Instant fetchedAt) {
}
