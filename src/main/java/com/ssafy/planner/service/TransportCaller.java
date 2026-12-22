package com.ssafy.planner.service;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.external.TransportApiException;
import com.ssafy.planner.external.TransportApiException.Kind;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.repository.LoginRateLimiter;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * TAGO 호출의 문지기. 동시 호출 수, 초당 호출 수, 하루 호출 수(수단별, 사용자별)를 지키고 HTTP 호출 직전에 센다.
 * 초당 허용량 초과(23)만 한 번 다시 부른다. 외부를 부르는 동안 DB 트랜잭션과 연결을 잡지 않는다.
 */
@Component
public class TransportCaller {
    static final String USER_LIMIT = "USER_LIMIT";
    static final String REQUEST_SCOPE = "transport-lookup:user";
    static final String CALL_SCOPE = "transport-call:user";
    private static final Duration MAX_WAIT = Duration.ofSeconds(2);

    private final TransportProperties properties;
    private final DailyCallCounterRepository counters;
    private final LoginRateLimiter rateLimiter;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Semaphore concurrency;
    private final long gapNanos;
    private long nextSlot = System.nanoTime();

    TransportCaller(
            TransportProperties properties,
            DailyCallCounterRepository counters,
            LoginRateLimiter rateLimiter,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.counters = counters;
        this.rateLimiter = rateLimiter;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.concurrency = new Semaphore(properties.maxConcurrentCalls());
        this.gapNanos = TimeUnit.SECONDS.toNanos(1) / properties.maxCallsPerSecond();
    }

    /** 사용자 한 명의 조회 요청 수(1분). 넘으면 429 RATE_LIMITED. */
    public void requireRequestAllowed(long userId) {
        long retryAfter = consume(
                REQUEST_SCOPE, userId, properties.maxRequestsPerUserPerMinute(), Duration.ofMinutes(1));
        if (retryAfter > 0) {
            throw ApiException.rateLimited(retryAfter, "조회 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** 외부를 한 번 부른다. 정기 작업이면 {@code userId}가 null이다. */
    public <T> T call(TransportMode mode, Long userId, Supplier<T> request) {
        try {
            return callOnce(mode, userId, request);
        } catch (TransportApiException exception) {
            if (exception.kind() != Kind.RATE_LIMITED) {
                throw exception;
            }
            sleep(properties.rateLimitBackoff().toNanos());
            return callOnce(mode, userId, request);
        }
    }

    private <T> T callOnce(TransportMode mode, Long userId, Supplier<T> request) {
        try {
            if (!concurrency.tryAcquire(MAX_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new TransportApiException(Kind.TEMPORARY, "BUSY");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TransportApiException(Kind.TEMPORARY, "INTERRUPTED");
        }
        try {
            sleep(reserveSlot());
            if (userId != null && consume(
                    CALL_SCOPE, userId, properties.maxCallsPerUserPerDay(), Duration.ofDays(1)) > 0) {
                throw new TransportApiException(Kind.QUOTA, USER_LIMIT);
            }
            if (!counters.tryIncrement("TAGO:" + mode, LocalDate.now(clock), properties.maxCallsPerDay())) {
                throw new TransportApiException(Kind.QUOTA, "DAILY_LIMIT");
            }
            return request.get();
        } finally {
            concurrency.release();
        }
    }

    /** 다음 호출 차례까지 기다릴 시간. 줄이 너무 길면 부르지 않는다. */
    private synchronized long reserveSlot() {
        long now = System.nanoTime();
        long wait = Math.max(0, nextSlot - now);
        if (wait > MAX_WAIT.toNanos()) {
            throw new TransportApiException(Kind.TEMPORARY, "BUSY");
        }
        nextSlot = now + wait + gapNanos;
        return wait;
    }

    private long consume(String scope, long userId, int max, Duration window) {
        Long retryAfter = transactions.execute(status ->
                rateLimiter.consume(scope, Long.toString(userId), max, window, clock.instant()));
        return retryAfter == null ? 0 : retryAfter;
    }

    private static void sleep(long nanos) {
        try {
            TimeUnit.NANOSECONDS.sleep(nanos);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TransportApiException(Kind.TEMPORARY, "INTERRUPTED");
        }
    }
}
