package com.ssafy.planner.external;

import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.model.TransportTrip;

import java.time.LocalDate;
import java.util.List;

/** 국토교통부 TAGO 조회. 메서드 하나가 HTTP 호출 한 번이며 실패는 {@link TransportApiException}이다. */
public interface TransportApiClient {
    /** 버스 터미널 목록 한 쪽(1부터). */
    Page<Node> busTerminals(TransportMode mode, int page);

    /** 기차역 목록을 나눠 받을 도시. */
    List<City> trainCities();

    Page<Node> trainStations(City city, int page);

    /** 그 날짜에 출발하는 편 한 쪽(1부터). 다른 날짜로 온 편은 뺀다. */
    Page<TransportTrip> trips(
            TransportMode mode, String originExternalId, String destinationExternalId, LocalDate date, int page);

    record Node(String externalId, String name, String cityName) {
    }

    record City(String code, String name) {
    }

    /** `last`면 다음 쪽이 없다. */
    record Page<T>(List<T> items, boolean last) {
    }
}
