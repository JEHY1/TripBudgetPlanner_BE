package com.ssafy.planner.model;

/** 제공처 지점 코드 하나. 이름이 같은 고속버스 터미널은 코드마다 한 행이다. */
public record TransportNodeRecord(long id, TransportMode mode, String externalId, String name, String cityName) {
}
