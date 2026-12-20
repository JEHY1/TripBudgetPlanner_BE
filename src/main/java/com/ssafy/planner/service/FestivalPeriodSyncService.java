package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiClient;
import com.ssafy.planner.external.TourApiClient.TourApiFestival;
import com.ssafy.planner.external.TourApiClient.TourApiFestivalPage;
import com.ssafy.planner.external.TourApiException;
import com.ssafy.planner.repository.AttractionSyncRepository;
import com.ssafy.planner.service.TourApiCallBudget.Purpose;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 축제 기간 채우기(결정 D41). `searchFestival2` 목록을 매번 처음부터 끝까지 받아, 이미 적재된 축제 행의 기간만 바꾼다.
 * 목록이 작아(100건씩 수십 쪽) 커서를 두지 않는다. 실패하거나 한도를 다 쓰면 다음 실행이 처음부터 다시 한다.
 */
@Service
public class FestivalPeriodSyncService {
    static final String SCOPE_KEY = "festivalPeriods";
    static final String FESTIVAL_TYPE = "15";
    /** 시작일이 이 날 이후인 축제를 모두 받는다. 시작한 지 오래됐지만 아직 열리는 행사도 빠지지 않게 멀리 잡는다. */
    private static final String EVENT_START_DATE = "20100101";
    private static final Logger LOGGER = LoggerFactory.getLogger(FestivalPeriodSyncService.class);

    private final TourApiClient client;
    private final TourApiProperties properties;
    private final TourApiCallBudget budget;
    private final AttractionSyncRepository repository;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    FestivalPeriodSyncService(
            TourApiClient client,
            TourApiProperties properties,
            TourApiCallBudget budget,
            AttractionSyncRepository repository,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.client = client;
        this.properties = properties;
        this.budget = budget;
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 한 번도 끝낸 적이 없을 때만 실행한다(배포 뒤 첫 기동). 예외를 던지지 않는다. */
    public void syncIfNeverCompleted() {
        try {
            boolean completed = repository.findState(properties.getSource(), SCOPE_KEY)
                    .filter(state -> state.lastSuccessAt() != null)
                    .isPresent();
            if (!completed) {
                sync();
            }
        } catch (RuntimeException exception) {
            LOGGER.warn("Festival period sync failed: {}", exception.getClass().getName());
        }
    }

    /** @return 끝까지 받았으면 true */
    public boolean sync() {
        if (!properties.hasServiceKey()
                || properties.getContentTypeIds().stream().noneMatch(id -> FESTIVAL_TYPE.equals(id.strip()))
                || !running.compareAndSet(false, true)) {
            return false;
        }
        try {
            return run();
        } finally {
            running.set(false);
        }
    }

    private boolean run() {
        int pageSize = Math.max(1, properties.getPageSize());
        int read = 0;
        int updated = 0;
        for (int pageNo = 1; ; pageNo++) {
            TourApiFestivalPage page;
            try {
                page = fetch(pageNo, pageSize);
            } catch (TourApiException exception) {
                LOGGER.warn("Festival period sync stopped at page {}: {} (read={} updated={})",
                        pageNo, exception.code(), read, updated);
                return false;
            }
            List<TourApiFestival> festivals = page.items();
            read += festivals.size();
            Integer changed = transactions.execute(status -> festivals.stream().mapToInt(this::update).sum());
            updated += changed == null ? 0 : changed;
            if (festivals.isEmpty() || (long) pageNo * pageSize >= page.totalCount()) {
                break;
            }
        }
        Instant now = clock.instant();
        repository.ensureState(properties.getSource(), SCOPE_KEY, now);
        repository.updateState(properties.getSource(), SCOPE_KEY, null, now, clock.millis(), now);
        LOGGER.info("Festival period sync finished: read={} updated={}", read, updated);
        return true;
    }

    private TourApiFestivalPage fetch(int pageNo, int pageSize) {
        long backoffMillis = Math.max(0, properties.getInitialBackoff().toMillis());
        for (int attempt = 1; ; attempt++) {
            if (!budget.tryAcquire(Purpose.FESTIVAL)) {
                throw new TourApiException(TourApiException.Kind.ABORT_RUN, "CALL_BUDGET_EXHAUSTED");
            }
            try {
                return client.fetchFestivalPage(EVENT_START_DATE, pageNo, pageSize);
            } catch (TourApiException exception) {
                if (exception.kind() != TourApiException.Kind.RETRYABLE
                        || attempt >= Math.max(1, properties.getMaxAttempts())) {
                    throw exception;
                }
                AttractionSyncService.sleep(backoffMillis);
                backoffMillis *= 2;
            }
        }
    }

    private int update(TourApiFestival festival) {
        if (festival.contentId() == null) {
            return 0;
        }
        LocalDate start = parse(festival.startDate());
        LocalDate end = parse(festival.endDate());
        // 한쪽만 있거나 앞뒤가 바뀐 기간은 믿을 수 없으므로 모르는 것으로 둔다
        boolean valid = start != null && end != null && !end.isBefore(start);
        return repository.updateEventPeriod(
                festival.contentId(), valid ? start : null, valid ? end : null, clock.instant());
    }

    private static LocalDate parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }
}
