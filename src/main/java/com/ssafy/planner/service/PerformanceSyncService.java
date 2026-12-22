package com.ssafy.planner.service;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.PerformanceApiClient;
import com.ssafy.planner.external.PerformanceApiClient.Item;
import com.ssafy.planner.external.PerformanceApiClient.ListPage;
import com.ssafy.planner.external.PerformanceApiException;
import com.ssafy.planner.external.PerformanceApiException.Kind;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.model.RegionRecord;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.PerformanceRepository.Listed;
import com.ssafy.planner.repository.PerformanceRepository.SyncState;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.service.PerformanceCaller.Purpose;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 앞으로 93일의 공연 목록과 요금 안내를 미리 받는다(결정 D46).
 *
 * <p>목록은 쪽마다 저장한다. 끝까지 받은 날에만 사라진 공연을 표시하므로, 중간에 멈춰도 다음 실행이 처음부터 다시
 * 받으면 된다. 요금 안내는 공연마다 받은 시각을 남겨, 멈춘 곳부터 이어서 받는다. 어느 단계도 사용자가 담은 장소나
 * 예산을 바꾸지 않는다.
 */
@Service
public class PerformanceSyncService {
    static final Duration LIST_VALID_FOR = Duration.ofHours(24);
    private static final Duration DETAIL_VALID_FOR = Duration.ofDays(7);
    private static final int KEEP_ENDED_DAYS = 90;
    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private static final int BATCH = 200;
    /** 이보다 많이 사라지면 제공처 이상으로 보고 표시하지 않는다. */
    private static final double MAX_MISSING_RATIO = 0.2;
    /** 공연이 아닌 분야. 축제는 TourAPI로 받는다. */
    private static final Set<String> OTHER_REALMS =
            Set.of("전시", "행사/축제", "교육/체험", "도서", "체육", "기타");
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);
    private static final Logger LOGGER = LoggerFactory.getLogger(PerformanceSyncService.class);

    private final PerformanceProperties properties;
    private final PerformanceApiClient client;
    private final PerformanceCaller caller;
    private final PerformanceDetailFetcher details;
    private final PerformanceRepository repository;
    private final TripRepository tripRepository;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    PerformanceSyncService(
            PerformanceProperties properties,
            PerformanceApiClient client,
            PerformanceCaller caller,
            PerformanceDetailFetcher details,
            PerformanceRepository repository,
            TripRepository tripRepository,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.client = client;
        this.caller = caller;
        this.details = details;
        this.repository = repository;
        this.tripRepository = tripRepository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 목록과 요금 안내를 모두 새로 맞춘다. */
    public void sync() {
        run(true);
    }

    /** 끝내지 못한 것만 이어 한다. 목록을 끝까지 받은 지 24시간이 안 됐으면 요금 안내만 받는다. */
    public void resume() {
        run(false);
    }

    private void run(boolean forceList) {
        if (!properties.enabled()) {
            return;
        }
        if (!properties.hasServiceKey()) {
            LOGGER.warn("Performance sync skipped: service key is not configured (CULTURE_SERVICE_KEY)");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            LOGGER.info("Performance sync skipped: already running");
            return;
        }
        try {
            boolean usable = true;
            if (forceList || listDue()) {
                usable = syncList();
            }
            recalculatePrices();
            if (usable) {
                syncDetails();
            }
        } catch (RuntimeException exception) {
            LOGGER.error("Performance sync failed: {}", exception.getClass().getName());
        } finally {
            running.set(false);
        }
    }

    private boolean listDue() {
        return repository.findSyncState()
                .map(state -> !state.listCompletedAt().isAfter(clock.instant().minus(LIST_VALID_FOR)))
                .orElse(true);
    }

    /** 실패해도 키나 한도 문제가 아니면 true다. 그때는 요금 안내라도 이어 받는다. */
    private boolean syncList() {
        LocalDate from = LocalDate.now(clock);
        LocalDate through = from.plusDays(properties.collectDays() - 1L);
        Instant startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        List<RegionRecord> regions = tripRepository.listRegions();
        Set<String> received = new HashSet<>();
        int saved = 0;
        int invalid = 0;
        int unknownRegions = 0;
        try {
            int total = Integer.MAX_VALUE;
            for (int page = 1; received.size() < total; page++) {
                int number = page;
                ListPage result = caller.call(Purpose.LIST, () -> client.list(from, through, number));
                total = result.totalCount();
                int before = received.size();
                List<Listed> rows = new ArrayList<>();
                for (Item item : result.items()) {
                    // 식별자가 없는 행도 받은 수에는 넣어야 끝까지 받았는지 알 수 있다
                    String id = item.externalId() == null ? "missing-" + page + "-" + received.size() : item.externalId();
                    if (!received.add(id) || OTHER_REALMS.contains(String.valueOf(item.realm()))) {
                        continue;
                    }
                    Listed row = toRow(item, regions);
                    if (row == null) {
                        invalid++;
                        continue;
                    }
                    unknownRegions += row.regionId() == null ? 1 : 0;
                    rows.add(row);
                }
                if (total <= 0 || received.size() == before) {
                    // 빈 목록이거나, 받는 사이 목록이 바뀌어 다 받았다고 말할 수 없다
                    throw new PerformanceApiException(Kind.TEMPORARY, "INCOMPLETE_LIST");
                }
                transactions.executeWithoutResult(status -> repository.upsert(rows, startedAt));
                saved += rows.size();
            }
        } catch (PerformanceApiException exception) {
            LOGGER.warn("Performance list failed: code={} saved={}", exception.code(), saved);
            return exception.kind() == Kind.TEMPORARY || exception.kind() == Kind.RATE_LIMITED;
        }
        int missing = finishList(from, through, startedAt);
        int deleted = repository.deleteUnusedEndedBefore(from.minusDays(KEEP_ENDED_DAYS));
        LOGGER.info("Performance list finished: received={} saved={} invalid={} unknownRegion={} missing={} deleted={}",
                received.size(), saved, invalid, unknownRegions, missing, deleted);
        return true;
    }

    private int finishList(LocalDate from, LocalDate through, Instant startedAt) {
        Integer missing = transactions.execute(status -> {
            int listed = repository.countListed(from, through);
            int notSeen = repository.countNotSeenSince(from, through, startedAt);
            boolean suspicious = notSeen > listed * MAX_MISSING_RATIO;
            if (suspicious) {
                LOGGER.warn("Performance list shrank too much, nothing marked: before={} missing={}", listed, notSeen);
            } else {
                repository.markMissing(from, through, startedAt);
            }
            repository.saveSyncState(new SyncState(startedAt, through));
            return suspicious ? 0 : notSeen;
        });
        return Objects.requireNonNull(missing);
    }

    private static Listed toRow(Item item, List<RegionRecord> regions) {
        String externalId = item.externalId();
        String name = ExternalText.plainLine(item.title(), 200);
        LocalDate start = date(item.startDate());
        LocalDate end = date(item.endDate());
        if (externalId == null || !externalId.matches("[0-9A-Za-z_-]{1,20}") || name == null || start == null
                || end == null || end.isBefore(start)) {
            return null;
        }
        RegionRecord region = ChatRegions.resolve(ExternalText.plainLine(item.area(), 50), regions).region();
        return new Listed(externalId, name, ExternalText.plainLine(item.place(), 200),
                region == null ? null : region.id(), ExternalText.plainLine(item.sigungu(), 50),
                ExternalText.plainLine(item.realm(), 50), start, end);
    }

    private static LocalDate date(String value) {
        try {
            return value == null ? null : LocalDate.parse(value, DATE);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }

    private void syncDetails() {
        LocalDate today = LocalDate.now(clock);
        LocalDate through = today.plusDays(properties.collectDays() - 1L);
        List<PerformanceRecord> due = repository.findDetailDue(
                today, through, clock.instant().minus(DETAIL_VALID_FOR), properties.maxDetailSyncCallsPerDay());
        int fetched = 0;
        int failed = 0;
        int consecutiveFailures = 0;
        for (PerformanceRecord performance : due) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                details.fetch(performance, Purpose.DETAIL_SYNC);
                fetched++;
                consecutiveFailures = 0;
            } catch (PerformanceApiException exception) {
                failed++;
                LOGGER.warn("Performance detail failed: code={}", exception.code());
                if (exception.kind() == Kind.QUOTA || exception.kind() == Kind.AUTH
                        || ++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    break;
                }
            }
        }
        LOGGER.info("Performance detail sync finished: due={} fetched={} failed={}", due.size(), fetched, failed);
    }

    /** 금액 읽는 규칙이 바뀌었으면 저장해 둔 글로 다시 계산한다. 외부를 부르지 않는다. */
    private void recalculatePrices() {
        long afterId = 0;
        List<PerformanceRecord> rows;
        do {
            rows = repository.findWithPriceText(afterId, BATCH);
            for (PerformanceRecord row : rows) {
                afterId = row.id();
                FeeText.Fee fee = FeeText.read(row.priceText());
                if (!fee.state().name().equals(row.priceState())
                        || !Objects.equals(fee.sortAmount(), row.sortAmount())) {
                    repository.savePrice(row.id(), fee.state().name(), fee.sortAmount());
                }
            }
        } while (rows.size() == BATCH);
    }
}
