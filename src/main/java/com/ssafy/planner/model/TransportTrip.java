package com.ssafy.planner.model;

import java.time.LocalDateTime;

/** 운행 한 편. 시각은 한국 시간이고, 제공처가 운임이나 도착 시각을 주지 않으면 null이다. */
public record TransportTrip(String grade, Long fare, LocalDateTime departAt, LocalDateTime arriveAt) {
}
