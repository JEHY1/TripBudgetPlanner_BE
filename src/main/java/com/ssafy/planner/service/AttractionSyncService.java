package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiClient;
import com.ssafy.planner.external.TourApiClient.SyncPageQuery;
import com.ssafy.planner.external.TourApiClient.TourApiItem;
import com.ssafy.planner.external.TourApiClient.TourApiPage;
import com.ssafy.planner.external.TourApiClient.TourApiRegion;
import com.ssafy.planner.external.TourApiException;
import com.ssafy.planner.model.AttractionSyncResult;
import com.ssafy.planner.model.AttractionSyncResult.ScopeResult;
import com.ssafy.planner.model.AttractionSyncResult.ScopeStatus;
import com.ssafy.planner.repository.AttractionSyncRepository;
import com.ssafy.planner.repository.AttractionSyncRepository.AttractionUpsert;
import com.ssafy.planner.repository.AttractionSyncRepository.SyncState;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * TourAPI(KorService2) 관광정보 동기화(데이터 모델 및 배치 명세 4.1, FR-ATT-04·05, FR-BAT-02·03·05).
 *
 * <ul>
 *   <li>관광지 유형: 매뉴얼의 관광타입(contentTypeId) 코드표를 `place_types.code`로 upsert한다(유형 목록 API는 없음).</li>
 *   <li>지역: `ldongCode2` 시도 목록으로 법정동 코드가 연결된 지역(V7)의 이름을 갱신한다. 연결되지 않은 코드는 만들지 않고 경고만 남긴다.</li>
 *   <li>관광지: 관광타입마다 범위(scope) 하나. 커서가 없으면 `areaBasedSyncList2`(showflag=1)로 최초 전체 적재,
 *       끝나면 적재 시작일부터 수정일(modifiedtime) 하루 단위 증분으로 오늘까지 따라잡는다.
 *       showflag=0(비표출)은 물리 삭제 대신 비활성으로 바꾼다.</li>
 *   <li>페이지마다 트랜잭션 하나: 범위 상태 행을 `FOR UPDATE`로 잠그고 커서가 읽은 값 그대로인지 확인한 뒤
 *       upsert와 커서 이동을 같이 커밋한다. 다른 인스턴스가 먼저 커서를 옮겼으면 이 범위를 멈춘다.</li>
 *   <li>timeout·429·5xx·일시 오류 코드는 지수 backoff로 제한 횟수만 재시도한다. 인증 실패·일일 한도 초과는
 *       이번 실행을 멈춘다. 한 실행의 호출 수(재시도 포함)는 `max-calls-per-run`을 넘지 않으며, 다 쓰면 커서를 남기고
 *       다음 실행이 이어 받는다.</li>
 * </ul>
 * 서비스 키가 없으면 아무 호출도 하지 않고 경고만 남긴다.
 */
@Service
public class AttractionSyncService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionSyncService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final int NAME_MAX = 200;
    private static final int ADDRESS_MAX = 500;
    private static final int IMAGE_URL_MAX = 1000;

    /** TourAPI v4.4 매뉴얼 국문 관광타입(ContentTypeId) 코드표. */
    static final Map<String, String> CONTENT_TYPES = contentTypes();

    private final TourApiClient client;
    private final TourApiProperties properties;
    private final AttractionSyncRepository repository;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    AttractionSyncService(
            TourApiClient client,
            TourApiProperties properties,
            AttractionSyncRepository repository,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.client = client;
        this.properties = properties;
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 지역·유형·관광지를 동기화한다. 같은 인스턴스에서 이미 실행 중이면 건너뛴다. */
    public AttractionSyncResult syncAll() {
        long runId = clock.millis();
        if (!properties.hasServiceKey()) {
            LOGGER.warn("Attraction sync {} skipped: TourAPI service key is not configured (TOUR_API_SERVICE_KEY)", runId);
            return new AttractionSyncResult(runId, AttractionSyncResult.Status.SKIPPED, 0, List.of());
        }
        if (!running.compareAndSet(false, true)) {
            LOGGER.warn("Attraction sync {} skipped: another sync is running in this instance", runId);
            return new AttractionSyncResult(runId, AttractionSyncResult.Status.SKIPPED, 0, List.of());
        }
        long startedNanos = System.nanoTime();
        try {
            Run run = new Run(runId);
            syncPlaceTypes();
            syncRegions(run);
            Map<String, Long> regionIds = repository.regionIdsByLdongCode();
            Map<String, Long> typeIds = repository.placeTypeIdsByCode();
            List<ScopeResult> scopes = new ArrayList<>();
            for (String contentTypeId : properties.getContentTypeIds()) {
                String scopeKey = scopeKey(contentTypeId);
                if (run.abortCode != null) {
                    scopes.add(new ScopeResult(scopeKey, ScopeStatus.FAILED, 0, 0, 0, run.abortCode));
                    continue;
                }
                ScopeResult scope = syncScope(run, contentTypeId.strip(), regionIds, typeIds);
                scopes.add(scope);
                SyncState state = repository.findState(properties.getSource(), scopeKey).orElse(null);
                LOGGER.info("Attraction sync {} scope={} status={} read={} write={} skip={} error={} lastSuccessAt={}",
                        runId, scopeKey, scope.status(), scope.readCount(), scope.writeCount(), scope.skipCount(),
                        scope.errorCode(), state == null ? null : state.lastSuccessAt());
            }
            AttractionSyncResult.Status status = run.abortCode != null
                    ? AttractionSyncResult.Status.FAILED
                    : scopes.stream().allMatch(s -> s.status() == ScopeStatus.COMPLETED)
                            ? AttractionSyncResult.Status.COMPLETED
                            : AttractionSyncResult.Status.PARTIAL;
            AttractionSyncResult result = new AttractionSyncResult(runId, status, run.calls, List.copyOf(scopes));
            LOGGER.info("Attraction sync {} finished: status={} apiCalls={} read={} write={} skip={} elapsedMs={}",
                    runId, status, run.calls, result.readCount(), result.writeCount(), result.skipCount(),
                    Duration.ofNanos(System.nanoTime() - startedNanos).toMillis());
            return result;
        } finally {
            running.set(false);
        }
    }

    private void syncPlaceTypes() {
        transactions.executeWithoutResult(status -> {
            int order = 1;
            for (Map.Entry<String, String> type : CONTENT_TYPES.entrySet()) {
                repository.upsertPlaceType(type.getKey(), type.getValue(), order++);
            }
        });
    }

    /** 지역 이름 갱신은 부가 작업이라 실패해도 관광지 동기화는 계속한다(지역 매핑은 V7의 법정동 코드로 한다). */
    private void syncRegions(Run run) {
        List<TourApiRegion> regions;
        try {
            regions = callWithRetry(run, client::fetchSidoRegions);
        } catch (TourApiException exception) {
            LOGGER.warn("Attraction sync {} region refresh failed: {}", run.id, exception.code());
            return;
        } catch (CallBudgetExhausted exception) {
            LOGGER.warn("Attraction sync {} region refresh skipped: call budget exhausted", run.id);
            return;
        }
        transactions.executeWithoutResult(status -> {
            for (TourApiRegion region : regions) {
                if (repository.regionExistsByLdongCode(region.code())) {
                    repository.updateRegionNameByLdongCode(region.code(), truncate(region.name(), 100));
                } else {
                    LOGGER.warn("Attraction sync {} region code {} ({}) is not mapped to a region; not created",
                            run.id, region.code(), region.name());
                }
            }
        });
    }

    private ScopeResult syncScope(Run run, String contentTypeId, Map<String, Long> regionIds, Map<String, Long> typeIds) {
        String source = properties.getSource();
        String scopeKey = scopeKey(contentTypeId);
        LocalDate today = LocalDate.now(clock);
        repository.ensureState(source, scopeKey, clock.instant());
        Cursor cursor = transactions.execute(status -> {
            SyncState state = repository.lockState(source, scopeKey).orElseThrow();
            Cursor parsed = Cursor.parse(state.cursor());
            if (parsed == null) {
                if (state.cursor() != null) {
                    LOGGER.warn("Attraction sync {} scope={} has an unreadable cursor; restarting full load", run.id, scopeKey);
                }
                parsed = Cursor.full(today, 1);
                repository.updateState(source, scopeKey, parsed.format(), null, run.id, clock.instant());
            }
            return parsed;
        });
        int read = 0;
        int written = 0;
        int skipped = 0;
        int pageSize = Math.max(1, properties.getPageSize());
        while (true) {
            if (cursor.mode == Mode.INCR && cursor.date.isAfter(today)) {
                cursor = Cursor.incr(today, 1);
            }
            Cursor current = cursor;
            SyncPageQuery query = current.mode == Mode.FULL
                    ? new SyncPageQuery(contentTypeId, null, "1", "A", current.page, pageSize)
                    : new SyncPageQuery(contentTypeId, current.date.format(DATE), null, "C", current.page, pageSize);
            TourApiPage page;
            try {
                page = callWithRetry(run, () -> client.fetchSyncPage(query));
            } catch (CallBudgetExhausted exception) {
                return new ScopeResult(scopeKey, ScopeStatus.INCOMPLETE, read, written, skipped, "CALL_BUDGET_EXHAUSTED");
            } catch (TourApiException exception) {
                LOGGER.error("Attraction sync {} scope={} page failed at cursor {}: {}",
                        run.id, scopeKey, current.format(), exception.code());
                return new ScopeResult(scopeKey, ScopeStatus.FAILED, read, written, skipped, exception.code());
            }
            read += page.items().size();
            List<AttractionUpsert> rows = new ArrayList<>();
            for (TourApiItem item : page.items()) {
                AttractionUpsert row = toRow(item, contentTypeId, regionIds, typeIds);
                if (row == null) {
                    skipped++;
                    LOGGER.debug("Attraction sync {} scope={} skipped contentId={} region={}",
                            run.id, scopeKey, item.contentId(), item.lDongRegnCd());
                } else {
                    rows.add(row);
                }
            }
            boolean lastPage = page.items().isEmpty() || (long) current.page * pageSize >= page.totalCount();
            Cursor next;
            boolean caughtUp = false;
            if (!lastPage) {
                next = current.withPage(current.page + 1);
            } else if (current.mode == Mode.FULL) {
                // 적재하는 동안 바뀐 콘텐츠를 놓치지 않도록 적재 시작일부터 증분으로 따라잡는다.
                next = Cursor.incr(current.date, 1);
            } else if (current.date.isBefore(today)) {
                next = Cursor.incr(current.date.plusDays(1), 1);
            } else {
                // 오늘 이후 수정분을 다음 실행에서 다시 보도록 커서는 오늘 1페이지에 둔다.
                next = Cursor.incr(today, 1);
                caughtUp = true;
            }
            Instant successAt = caughtUp ? clock.instant() : null;
            Boolean committed = transactions.execute(status -> {
                SyncState state = repository.lockState(source, scopeKey).orElseThrow();
                if (!Objects.equals(state.cursor(), current.format())) {
                    return false;
                }
                Instant now = clock.instant();
                for (AttractionUpsert row : rows) {
                    repository.upsertAttraction(row, now);
                }
                repository.updateState(source, scopeKey, next.format(), successAt, run.id, now);
                return true;
            });
            if (!Boolean.TRUE.equals(committed)) {
                LOGGER.warn("Attraction sync {} scope={} cursor moved by another run; stopping this scope", run.id, scopeKey);
                return new ScopeResult(scopeKey, ScopeStatus.CONFLICT, read, written, skipped, "CURSOR_CONFLICT");
            }
            written += rows.size();
            if (caughtUp) {
                return new ScopeResult(scopeKey, ScopeStatus.COMPLETED, read, written, skipped, null);
            }
            cursor = next;
        }
    }

    private AttractionUpsert toRow(
            TourApiItem item, String scopeContentType, Map<String, Long> regionIds, Map<String, Long> typeIds) {
        if (item.contentId() == null || item.title() == null) {
            return null;
        }
        Long regionId = item.lDongRegnCd() == null ? null : regionIds.get(item.lDongRegnCd());
        if (regionId == null) {
            return null;
        }
        String contentType = item.contentTypeId() == null ? scopeContentType : item.contentTypeId();
        String address = joinAddress(item.addr1(), item.addr2());
        String image = properties.isStoreImageUrl() ? imageUrl(item.firstImage()) : null;
        return new AttractionUpsert(
                item.contentId(),
                contentType,
                regionId,
                typeIds.get(contentType),
                truncate(item.title(), NAME_MAX),
                address == null ? null : truncate(address, ADDRESS_MAX),
                image,
                !"0".equals(item.showflag()));
    }

    private <T> T callWithRetry(Run run, Supplier<T> call) {
        long backoffMillis = Math.max(0, properties.getInitialBackoff().toMillis());
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        for (int attempt = 1; ; attempt++) {
            if (run.calls >= properties.getMaxCallsPerRun()) {
                throw new CallBudgetExhausted();
            }
            run.calls++;
            try {
                return call.get();
            } catch (TourApiException exception) {
                if (exception.kind() == TourApiException.Kind.ABORT_RUN) {
                    run.abortCode = exception.code();
                    LOGGER.error("Attraction sync {} aborted by TourAPI error {}", run.id, exception.code());
                    throw exception;
                }
                if (exception.kind() == TourApiException.Kind.NON_RETRYABLE || attempt >= maxAttempts) {
                    throw exception;
                }
                LOGGER.warn("Attraction sync {} TourAPI call failed ({}), attempt {}/{}; retrying in {}ms",
                        run.id, exception.code(), attempt, maxAttempts, backoffMillis);
                sleep(backoffMillis);
                backoffMillis = backoffMillis * 2;
            }
        }
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TourApiException(TourApiException.Kind.ABORT_RUN, "INTERRUPTED");
        }
    }

    static String scopeKey(String contentTypeId) {
        return "contentType:" + contentTypeId.strip();
    }

    private static String joinAddress(String addr1, String addr2) {
        if (addr1 == null) {
            return addr2;
        }
        return addr2 == null ? addr1 : addr1 + " " + addr2;
    }

    private static String imageUrl(String url) {
        if (url == null || url.length() > IMAGE_URL_MAX) {
            return null;
        }
        return url.startsWith("http://") || url.startsWith("https://") ? url : null;
    }

    private static String truncate(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static Map<String, String> contentTypes() {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("12", "관광지");
        types.put("14", "문화시설");
        types.put("15", "축제공연행사");
        types.put("25", "여행코스");
        types.put("28", "레포츠");
        types.put("32", "숙박");
        types.put("38", "쇼핑");
        types.put("39", "음식점");
        return java.util.Collections.unmodifiableMap(types);
    }

    private enum Mode { FULL, INCR }

    /**
     * `attraction_sync_state.last_modified_cursor` 형식: `FULL:<적재 시작일 yyyyMMdd>:<다음 페이지>` 또는
     * `INCR:<수정일 yyyyMMdd>:<다음 페이지>`.
     */
    record Cursor(Mode mode, LocalDate date, int page) {
        static Cursor full(LocalDate startDate, int page) {
            return new Cursor(Mode.FULL, startDate, page);
        }

        static Cursor incr(LocalDate date, int page) {
            return new Cursor(Mode.INCR, date, page);
        }

        Cursor withPage(int nextPage) {
            return new Cursor(mode, date, nextPage);
        }

        String format() {
            return mode + ":" + date.format(DATE) + ":" + page;
        }

        static Cursor parse(String value) {
            if (value == null) {
                return null;
            }
            String[] parts = value.split(":");
            if (parts.length != 3) {
                return null;
            }
            try {
                int page = Integer.parseInt(parts[2]);
                return page < 1 ? null : new Cursor(Mode.valueOf(parts[0]), LocalDate.parse(parts[1], DATE), page);
            } catch (IllegalArgumentException | DateTimeParseException exception) {
                return null;
            }
        }
    }

    private static final class Run {
        private final long id;
        private int calls;
        private String abortCode;

        Run(long id) {
            this.id = id;
        }
    }

    private static final class CallBudgetExhausted extends RuntimeException {
        CallBudgetExhausted() {
            super(null, null, false, false);
        }
    }
}
