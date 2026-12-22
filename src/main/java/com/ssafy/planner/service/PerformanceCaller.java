package com.ssafy.planner.service;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.PerformanceApiException;
import com.ssafy.planner.external.PerformanceApiException.Kind;
import com.ssafy.planner.repository.DailyCallCounterRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 공연 제공처 호출의 문지기. 수집과 사용자 조회가 같은 간격 제한을 함께 쓰고, 용도별 하루 호출 수를 HTTP 호출 직전에 센다.
 * 초당 허용량 초과(23)만 한 번 다시 부른다. 외부를 부르는 동안 DB 트랜잭션과 연결을 잡지 않는다.
 */
@Component
class PerformanceCaller {
    enum Purpose { LIST, DETAIL_SYNC, DETAIL_VIEW }

    private static final long MAX_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);

    private final PerformanceProperties properties;
    private final DailyCallCounterRepository counters;
    private final Clock clock;
    private long nextSlot = System.nanoTime();

    PerformanceCaller(PerformanceProperties properties, DailyCallCounterRepository counters, Clock clock) {
        this.properties = properties;
        this.counters = counters;
        this.clock = clock;
    }

    <T> T call(Purpose purpose, Supplier<T> request) {
        try {
            return callOnce(purpose, request);
        } catch (PerformanceApiException exception) {
            if (exception.kind() != Kind.RATE_LIMITED) {
                throw exception;
            }
            sleep(properties.rateLimitBackoff().toNanos());
            return callOnce(purpose, request);
        }
    }

    private <T> T callOnce(Purpose purpose, Supplier<T> request) {
        sleep(reserveSlot());
        int limit = switch (purpose) {
            case LIST -> properties.maxListCallsPerDay();
            case DETAIL_SYNC -> properties.maxDetailSyncCallsPerDay();
            case DETAIL_VIEW -> properties.maxDetailViewCallsPerDay();
        };
        if (!counters.tryIncrement("CULTURE:" + purpose, LocalDate.now(clock), limit)) {
            throw new PerformanceApiException(Kind.QUOTA, "DAILY_LIMIT");
        }
        return request.get();
    }

    /** 다음 호출 차례까지 기다릴 시간. 줄이 너무 길면 부르지 않는다. */
    private synchronized long reserveSlot() {
        long now = System.nanoTime();
        long wait = Math.max(0, nextSlot - now);
        if (wait > MAX_WAIT_NANOS) {
            throw new PerformanceApiException(Kind.TEMPORARY, "BUSY");
        }
        nextSlot = now + wait + properties.callGap().toNanos();
        return wait;
    }

    private static void sleep(long nanos) {
        try {
            TimeUnit.NANOSECONDS.sleep(nanos);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PerformanceApiException(Kind.TEMPORARY, "INTERRUPTED");
        }
    }
}
