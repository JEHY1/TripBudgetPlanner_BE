package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.repository.DailyCallCounterRepository;

import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * TourAPI 하루 호출 한도(결정 D41). 용도마다 몫을 나눠 합이 `max-calls-per-day`를 넘지 않게 한다.
 * HTTP 호출 직전마다 세므로 재시도와 서버 재시작 뒤의 호출도 포함된다.
 */
@Component
public class TourApiCallBudget {
    public enum Purpose { SYNC, FESTIVAL, DETAIL }

    private final DailyCallCounterRepository counters;
    private final TourApiProperties properties;
    private final Clock clock;

    TourApiCallBudget(DailyCallCounterRepository counters, TourApiProperties properties, Clock clock) {
        this.counters = counters;
        this.properties = properties;
        this.clock = clock;
    }

    /** 호출해도 되면 1회를 쓰고 true. DB 트랜잭션 밖에서 부른다. */
    public boolean tryAcquire(Purpose purpose) {
        return counters.tryIncrement(
                properties.getSource() + ":" + purpose, LocalDate.now(clock), limit(purpose));
    }

    int limit(Purpose purpose) {
        int total = Math.max(0, properties.getMaxCallsPerDay());
        int festival = Math.clamp(properties.getFestivalMaxCallsPerDay(), 0, total);
        int detail = Math.clamp(properties.getDetailMaxCallsPerDay(), 0, total - festival);
        return switch (purpose) {
            case FESTIVAL -> festival;
            case DETAIL -> detail;
            case SYNC -> total - festival - detail;
        };
    }
}
