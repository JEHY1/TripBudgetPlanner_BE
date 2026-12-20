package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.model.AttractionSyncResult;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.service.TourApiCallBudget.Purpose;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 장소 데이터 보강(결정 D41): 축제 기간, 좌표, 소개와 하루 호출 한도. TourAPI는 목 서버다. */
@SpringBootTest
class AttractionEnrichmentIntegrationTest {
    private static final TourApiMockServer SERVER = startServer();

    @Autowired
    private FestivalPeriodSyncService festivalService;

    @Autowired
    private AttractionDescriptionService descriptionService;

    @Autowired
    private AttractionSyncService syncService;

    @Autowired
    private TourApiCallBudget budget;

    @Autowired
    private DailyCallCounterRepository counters;

    @Autowired
    private TourApiProperties properties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String prefix;
    private String originalSource;

    @DynamicPropertySource
    static void tourApiProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.tourapi.base-url", SERVER::baseUrl);
        registry.add("ssafy.tourapi.service-key", () -> "test-service-key");
        registry.add("ssafy.tourapi.sync-enabled", () -> "false");
        registry.add("ssafy.tourapi.page-size", () -> "2");
        registry.add("ssafy.tourapi.max-attempts", () -> "2");
        registry.add("ssafy.tourapi.initial-backoff", () -> "PT0.001S");
        registry.add("ssafy.tourapi.max-calls-per-day", () -> "20");
        registry.add("ssafy.tourapi.festival-max-calls-per-day", () -> "4");
        registry.add("ssafy.tourapi.detail-max-calls-per-day", () -> "2");
    }

    @BeforeEach
    void setUp() {
        SERVER.reset();
        originalSource = properties.getSource();
        prefix = "ITRICH-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        properties.setSource(prefix);
    }

    @AfterEach
    void cleanUp() {
        properties.setSource(originalSource);
        properties.setContentTypeIds(List.of("12", "14", "15", "25", "28", "32", "38", "39"));
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM attraction_sync_state WHERE source = ?", prefix);
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE counter_key LIKE ?", prefix + "%");
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Test
    void festivalPagesFillPeriodsOfExistingRowsOnly() {
        insert("A");
        insert("B");
        insert("C");
        jdbcTemplate.update("UPDATE attractions SET event_start_date = '2025-01-01', event_end_date = '2025-01-02'"
                + " WHERE external_content_id = ?", prefix + "A");
        SERVER.handler(request -> "1".equals(request.params().get("pageNo"))
                ? Response.json(TourApiMockServer.okBody(1, 2, 4, "["
                        + TourApiMockServer.festival(prefix + "A", "20261220", "20270105") + ","
                        + TourApiMockServer.festival(prefix + "B", "20261220", "20261201") + "]"))
                : Response.json(TourApiMockServer.okBody(2, 2, 4, "["
                        + TourApiMockServer.festival(prefix + "C", "", "20261201") + ","
                        + TourApiMockServer.festival(prefix + "UNKNOWN", "20261220", "20261221") + "]")));

        assertTrue(festivalService.sync());

        Map<String, Object> a = row("A");
        assertEquals("2026-12-20", a.get("event_start_date").toString());
        assertEquals("2027-01-05", a.get("event_end_date").toString());
        assertNull(row("B").get("event_start_date"));
        assertNull(row("C").get("event_end_date"));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attractions WHERE external_content_id = ?",
                Integer.class, prefix + "UNKNOWN"));
        assertEquals("searchFestival2", SERVER.requests().get(0).operation());
        assertEquals("20100101", SERVER.requests().get(0).params().get("eventStartDate"));

        SERVER.reset();
        festivalService.syncIfNeverCompleted();
        assertTrue(SERVER.requests().isEmpty(), "한 번 끝냈으면 기동 때 다시 받지 않는다");
    }

    @Test
    void festivalSyncStopsAtItsDailyShareAndRetriesLater() {
        SERVER.handler(request -> new Response(503, ""));
        assertFalse(festivalService.sync());
        assertFalse(festivalService.sync());
        assertFalse(festivalService.sync());

        assertEquals(4, SERVER.requests().size());
        assertTrue(budget.tryAcquire(Purpose.DETAIL), "다른 용도의 몫은 남아 있다");
    }

    @Test
    void attractionSyncStoresCoordinatesAndStopsAtItsDailyShare() {
        String type = "er" + prefix.substring(7, 13);
        properties.setContentTypeIds(List.of(type));
        SERVER.handler(request -> switch (request.operation()) {
            case "ldongCode2" -> Response.json(TourApiMockServer.okBody(1, 100, 0, null));
            default -> request.params().containsKey("modifiedtime")
                    ? Response.json(TourApiMockServer.okBody(1, 2, 0, null))
                    : Response.json(TourApiMockServer.okBody(1, 2, 2, "["
                            + TourApiMockServer.item(prefix + "A", type, "장소", "11", "1") + ","
                            + TourApiMockServer.item(prefix + "B", type, "좌표 없음", "11", "1")
                                    .replace("126.97", "0").replace("37.56", "") + "]"));
        });

        assertEquals(AttractionSyncResult.Status.COMPLETED, syncService.syncAll().status());
        assertEquals(0, new BigDecimal("126.97").compareTo((BigDecimal) row("A").get("longitude")));
        assertEquals(0, new BigDecimal("37.56").compareTo((BigDecimal) row("A").get("latitude")));
        assertNull(row("B").get("longitude"));
        assertNull(row("B").get("latitude"));

        while (budget.tryAcquire(Purpose.SYNC)) {
            // 남은 몫을 모두 쓴다
        }
        SERVER.requests().clear();
        assertEquals(AttractionSyncResult.Status.PARTIAL, syncService.syncAll().status());
        assertTrue(SERVER.requests().isEmpty());
        assertEquals(14, counters.count(prefix + ":SYNC", today()), "하루 20회에서 축제 4회와 소개 2회를 뺀 몫");
    }

    @Test
    void descriptionIsFetchedOnceAndStored() {
        long id = insert("A");
        SERVER.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 1,
                "[{\"contentid\": \"x\", \"overview\": \"첫 줄<br />둘째 <b>줄</b> &amp; 끝\"}]")));

        assertEquals(Optional.of("첫 줄\n둘째 줄 & 끝"), descriptionService.find(id, Duration.ofSeconds(5)));
        assertEquals(Optional.of("첫 줄\n둘째 줄 & 끝"), descriptionService.find(id, Duration.ofSeconds(5)));

        assertEquals(1, SERVER.requests().size());
        assertEquals("detailCommon2", SERVER.requests().get(0).operation());
        assertEquals(prefix + "A", SERVER.requests().get(0).params().get("contentId"));
    }

    @Test
    void missingDescriptionIsRememberedAndFailureIsRetriedWithinTheDailyShare() {
        long empty = insert("A");
        long failing = insert("B");
        SERVER.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 0, null)));
        assertTrue(descriptionService.find(empty, Duration.ofSeconds(5)).isEmpty());
        assertTrue(descriptionService.find(empty, Duration.ofSeconds(5)).isEmpty());
        assertEquals(1, SERVER.requests().size());
        assertNotNull(row("A").get("description_checked_at"));

        SERVER.handler(request -> new Response(503, ""));
        assertTrue(descriptionService.find(failing, Duration.ofSeconds(5)).isEmpty());
        assertNull(row("B").get("description_checked_at"));
        assertTrue(descriptionService.find(failing, Duration.ofSeconds(5)).isEmpty());
        assertEquals(2, SERVER.requests().size(), "하루 몫 2회를 다 썼다");
    }

    @Test
    void concurrentCallsNeverExceedTheLimit() throws Exception {
        String key = prefix + "concurrent";
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 40; i++) {
                results.add(executor.submit(() -> counters.tryIncrement(key, today(), 7)));
            }
        }
        int accepted = 0;
        for (Future<Boolean> result : results) {
            accepted += result.get() ? 1 : 0;
        }
        assertEquals(7, accepted);
        assertEquals(7, counters.count(key, today()));
    }

    private static LocalDate today() {
        return LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    }

    private long insert(String suffix) {
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name,"
                + " synced_at, created_at, updated_at)"
                + " VALUES (?, '15', (SELECT id FROM regions WHERE code = '1'), ?, NOW(), NOW(), NOW())",
                prefix + suffix, "보강 테스트 " + suffix);
        return ((Number) row(suffix).get("id")).longValue();
    }

    private Map<String, Object> row(String suffix) {
        return jdbcTemplate.queryForMap("SELECT * FROM attractions WHERE external_content_id = ?", prefix + suffix);
    }

    private static TourApiMockServer startServer() {
        try {
            return new TourApiMockServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
