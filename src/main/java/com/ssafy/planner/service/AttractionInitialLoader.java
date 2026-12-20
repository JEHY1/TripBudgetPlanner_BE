package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.model.AttractionSyncResult;
import com.ssafy.planner.repository.AttractionSyncRepository;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 서버를 처음 띄웠을 때 관광지가 비어 있으면 TourAPI로 채운다(결정 D23, 데이터 모델 및 배치 명세 4.1.1).
 *
 * <ul>
 *   <li>적재는 02:00 동기화와 같은 {@link AttractionSyncService#syncAll()}을 한 번 부르는 것이다. 범위(전국 전체·관광타입 8종),
 *       커서, 호출 한도, 재시도, 잠금(인스턴스 안 중복 실행 방지 + 범위 행 `FOR UPDATE`·커서 비교)이 모두 같다.</li>
 *   <li>{@link ApplicationReadyEvent} 뒤 별도 데몬 스레드에서 돌아 기동을 막지 않는다.</li>
 *   <li>실행 조건: 동기화 대상 관광타입의 관광지가 하나도 없거나(local 시드 행 제외), 최초 적재를 시작했지만 한 번도
 *       끝내지 못한 범위(`last_success_at` 없음, 지역 다시 받기 포함)가 있을 때. 뒤 조건 덕분에 적재가 중간에 멈춰 행이 일부만 들어가도
 *       다음 시작에서 이어서 한다(02:00 실행도 같은 커서를 이어 받는다).</li>
 *   <li>키가 없거나 호출이 실패해도 경고 로그만 남기고 서버는 계속 동작한다. 키는 로그에 남기지 않는다.</li>
 *   <li>이어서 축제 기간을 한 번도 끝까지 받은 적이 없으면 받는다({@link FestivalPeriodSyncService}, 결정 D41).</li>
 * </ul>
 */
@Component
public class AttractionInitialLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionInitialLoader.class);
    static final String THREAD_NAME = "attraction-initial-load";

    private final AttractionSyncService syncService;
    private final AttractionSyncRepository repository;
    private final TourApiProperties properties;
    private final FestivalPeriodSyncService festivalService;
    private volatile Thread worker;

    AttractionInitialLoader(
            AttractionSyncService syncService, AttractionSyncRepository repository, TourApiProperties properties,
            FestivalPeriodSyncService festivalService) {
        this.syncService = syncService;
        this.repository = repository;
        this.properties = properties;
        this.festivalService = festivalService;
    }

    public enum Decision {
        /** 설정(`TOUR_API_INITIAL_LOAD_ENABLED=false`)으로 꺼 둠. */
        DISABLED,
        /** 서비스 키가 없어 호출하지 않음. */
        NO_SERVICE_KEY,
        /** 이미 관광지가 있고 다시 받을 지역이 없으며 모든 범위가 한 번 이상 끝까지 동기화됨. */
        ALREADY_LOADED,
        /** 02:00 동기화 등 같은 인스턴스의 다른 동기화가 실행 중이라 건너뜀. */
        LOCKED,
        /** 적재를 실행함(결과 상태는 {@link Outcome#result()}). */
        RAN,
        /** 예상하지 못한 오류(DB 등). 서버는 계속 동작한다. */
        ERROR
    }

    public record Outcome(Decision decision, AttractionSyncResult result) {
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!properties.isInitialLoadEnabled()) {
            LOGGER.info("Attraction initial load is disabled (TOUR_API_INITIAL_LOAD_ENABLED=false)");
            return;
        }
        Thread thread = new Thread(() -> {
            loadIfNeeded();
            festivalService.syncIfNeverCompleted();
        }, THREAD_NAME);
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    /** 필요하면 최초 적재를 실행한다. 어떤 경우에도 예외를 던지지 않는다. */
    public Outcome loadIfNeeded() {
        if (!properties.hasServiceKey()) {
            LOGGER.warn("Attraction initial load skipped: TourAPI service key is not configured (TOUR_API_SERVICE_KEY);"
                    + " it will be retried on the next start or by the 02:00 sync");
            return new Outcome(Decision.NO_SERVICE_KEY, null);
        }
        long startedNanos = System.nanoTime();
        try {
            List<String> contentTypeIds = properties.getContentTypeIds().stream().map(String::strip).toList();
            List<String> scopeKeys = contentTypeIds.stream().map(AttractionSyncService::scopeKey).toList();
            long existing = repository.countSyncedAttractions(contentTypeIds);
            List<String> unfinished = new ArrayList<>(repository.pendingRegionBackfills(properties.getSource()));
            unfinished.addAll(repository.scopesNeverCompleted(properties.getSource(), scopeKeys));
            if (existing > 0 && unfinished.isEmpty()) {
                LOGGER.info("Attraction initial load skipped: {} attractions already loaded", existing);
                return new Outcome(Decision.ALREADY_LOADED, null);
            }
            LOGGER.info("Attraction initial load started: existingAttractions={} unfinishedScopes={} contentTypes={}"
                            + " maxCallsPerRun={}",
                    existing, unfinished, contentTypeIds, properties.getMaxCallsPerRun());
            AttractionSyncResult result = syncService.syncAll();
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
            if (result.status() == AttractionSyncResult.Status.SKIPPED) {
                LOGGER.warn("Attraction initial load skipped: another attraction sync is running in this instance;"
                        + " it will be retried on the next start or by the 02:00 sync");
                return new Outcome(Decision.LOCKED, result);
            }
            Map<String, Long> byRegion = repository.countActiveByRegion(contentTypeIds);
            LOGGER.info("Attraction initial load active attractions by region: {}", byRegion);
            if (result.status() == AttractionSyncResult.Status.COMPLETED) {
                LOGGER.info("Attraction initial load finished: status={} apiCalls={} read={} write={} skip={}"
                                + " activeTotal={} elapsedMs={}",
                        result.status(), result.apiCalls(), result.readCount(), result.writeCount(), result.skipCount(),
                        byRegion.values().stream().mapToLong(Long::longValue).sum(), elapsedMs);
            } else {
                LOGGER.warn("Attraction initial load not finished: status={} apiCalls={} read={} write={} skip={}"
                                + " activeTotal={} elapsedMs={}; remaining scopes resume from their cursor on the next"
                                + " start or by the 02:00 sync",
                        result.status(), result.apiCalls(), result.readCount(), result.writeCount(), result.skipCount(),
                        byRegion.values().stream().mapToLong(Long::longValue).sum(), elapsedMs);
            }
            return new Outcome(Decision.RAN, result);
        } catch (RuntimeException exception) {
            // 예외 메시지에는 요청 URL(서비스 키 포함)이 들어갈 수 있는 구현이 있어 클래스 이름만 남긴다.
            LOGGER.warn("Attraction initial load failed ({}); the server keeps running and it will be retried on the"
                    + " next start or by the 02:00 sync", exception.getClass().getName());
            return new Outcome(Decision.ERROR, null);
        }
    }

    /** 테스트용: 기동 때 시작한 백그라운드 스레드(시작하지 않았으면 null). */
    Thread worker() {
        return worker;
    }

    @PreDestroy
    void stop() {
        Thread thread = worker;
        if (thread != null && thread.isAlive()) {
            thread.interrupt();
        }
    }
}
