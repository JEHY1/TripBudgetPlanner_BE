package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiClient;
import com.ssafy.planner.external.TourApiException;
import com.ssafy.planner.model.AttractionFeeRecord;
import com.ssafy.planner.repository.AttractionFeeRepository;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.service.TourApiCallBudget.Purpose;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 입장료 안내를 한 번 불러 저장한다(결정 D47). 외부를 부르는 동안 DB 트랜잭션과 연결을 잡지 않는다. */
@Component
public class AttractionFeeFetcher {
    enum Outcome {
        SAVED,
        /** 같은 장소를 다른 요청이 받고 있다. */
        BUSY,
        LIMITED,
        FAILED,
        /** 키나 접근 문제라서 다른 장소도 실패한다. */
        ABORTED
    }

    static final String CALL_SCOPE = "attraction-fee-call:user";
    private static final String QUOTA_EXCEEDED = "22";
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionFeeFetcher.class);

    private final TourApiProperties properties;
    private final TourApiClient client;
    private final TourApiCallBudget budget;
    private final AttractionFeeRepository repository;
    private final LoginRateLimiter rateLimiter;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    AttractionFeeFetcher(
            TourApiProperties properties,
            TourApiClient client,
            TourApiCallBudget budget,
            AttractionFeeRepository repository,
            LoginRateLimiter rateLimiter,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.client = client;
        this.budget = budget;
        this.repository = repository;
        this.rateLimiter = rateLimiter;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** @param userId 정기 작업이면 null이고 사용자 한도를 세지 않는다 */
    Outcome fetch(AttractionFeeRecord attraction, Long userId, Duration timeout) {
        if (!running.add(attraction.attractionId())) {
            return Outcome.BUSY;
        }
        try {
            if (userId != null && !allowedFor(userId) || !budget.tryAcquire(Purpose.FEE)) {
                return Outcome.LIMITED;
            }
            String text = AttractionFeeText.toText(
                    client.fetchFees(attraction.externalId(), attraction.contentType(), timeout));
            repository.save(attraction.attractionId(), text, clock.instant());
            return Outcome.SAVED;
        } catch (TourApiException exception) {
            LOGGER.warn("Attraction fee fetch failed: {}", exception.code());
            if (QUOTA_EXCEEDED.equals(exception.code())) {
                return Outcome.LIMITED;
            }
            return exception.kind() == TourApiException.Kind.ABORT_RUN ? Outcome.ABORTED : Outcome.FAILED;
        } finally {
            running.remove(attraction.attractionId());
        }
    }

    private boolean allowedFor(long userId) {
        Long retryAfter = transactions.execute(status -> rateLimiter.consume(
                CALL_SCOPE, Long.toString(userId), properties.getFeeMaxCallsPerUserPerDay(), Duration.ofDays(1),
                clock.instant()));
        return retryAfter == null || retryAfter == 0;
    }
}
