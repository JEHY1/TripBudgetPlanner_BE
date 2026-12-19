package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Request;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.model.AttractionSyncResult;
import com.ssafy.planner.model.AttractionSyncResult.ScopeStatus;
import com.ssafy.planner.repository.AttractionSyncRepository;
import com.ssafy.planner.service.AttractionInitialLoader.Decision;
import com.ssafy.planner.service.AttractionInitialLoader.Outcome;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 기동 시 관광지 최초 적재(결정 D23)를 로컬 DB와 TourAPI 목 서버로 확인한다. 실제 TourAPI는 호출하지 않는다.
 * 로컬 DB의 실제 관광지에 닿지 않도록 테스트마다 전용 관광타입 코드와 source를 쓰고 만든 행만 지운다
 * ("비어 있음" 판단은 동기화 대상 관광타입 기준이라 테스트 관광타입에는 행이 없다).
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AttractionInitialLoaderIntegrationTest {
    private static final String STARTUP_TYPE = "il" + UUID.randomUUID().toString().substring(0, 6);
    private static final String STARTUP_SOURCE = "TEST-IL-" + UUID.randomUUID().toString().substring(0, 8);
    private static final String STARTUP_PREFIX = "ITINIT-" + STARTUP_SOURCE + "-";
    /** 기동 시 백그라운드 적재를 첫 요청에서 붙잡아 두어, 적재가 끝나기 전에 컨텍스트(서버)가 떠 있음을 확인한다. */
    private static final CountDownLatch STARTUP_GATE = new CountDownLatch(1);
    private static volatile Boolean startupLoadWasRunningWhenServerUp;
    /** 위 상수를 쓰므로 그 뒤에 초기화한다. */
    private static final TourApiMockServer SERVER = startServer();

    @Autowired
    private AttractionInitialLoader loader;

    @Autowired
    private AttractionSyncService syncService;

    @Autowired
    private TourApiProperties properties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String source;
    private String type;
    private String prefix;
    private String originalSource;
    private List<String> originalTypes;
    private final List<String> sources = new ArrayList<>();

    @DynamicPropertySource
    static void tourApiProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.tourapi.base-url", SERVER::baseUrl);
        registry.add("ssafy.tourapi.service-key", () -> "test-service-key");
        registry.add("ssafy.tourapi.sync-enabled", () -> "false");
        registry.add("ssafy.tourapi.initial-load-enabled", () -> "true");
        registry.add("ssafy.tourapi.source", () -> STARTUP_SOURCE);
        registry.add("ssafy.tourapi.content-type-ids", () -> STARTUP_TYPE);
        registry.add("ssafy.tourapi.page-size", () -> "2");
        registry.add("ssafy.tourapi.max-attempts", () -> "2");
        registry.add("ssafy.tourapi.initial-backoff", () -> "PT0.001S");
        registry.add("ssafy.tourapi.max-calls-per-run", () -> "50");
    }

    @BeforeEach
    void setUp() throws InterruptedException {
        Thread startup = loader.worker();
        if (startupLoadWasRunningWhenServerUp == null) {
            startupLoadWasRunningWhenServerUp = startup != null && startup.isAlive();
        }
        STARTUP_GATE.countDown();
        if (startup != null) {
            startup.join(TimeUnit.SECONDS.toMillis(30));
        }
        SERVER.reset();
        originalSource = properties.getSource();
        originalTypes = properties.getContentTypeIds();
        String id = UUID.randomUUID().toString().substring(0, 6);
        source = "TEST-IL-" + id;
        type = "il" + id;
        prefix = "ITINIT-" + id + "-";
        sources.add(source);
        properties.setSource(source);
        properties.setContentTypeIds(List.of(type));
    }

    @AfterEach
    void cleanUp() {
        properties.setSource(originalSource);
        properties.setContentTypeIds(originalTypes);
        properties.setServiceKey("test-service-key");
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_type = ?", type);
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", "%" + prefix + "%");
        for (String s : sources) {
            jdbcTemplate.update("DELETE FROM attraction_sync_state WHERE source = ?", s);
        }
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Test
    @Order(1)
    void startupLoadsEmptyTableInBackgroundWithoutBlockingStartup() {
        sources.add(STARTUP_SOURCE);
        try {
            assertTrue(startupLoadWasRunningWhenServerUp, "startup load should still be running after the context is up");
            Thread startup = loader.worker();
            assertNotNull(startup);
            assertEquals(AttractionInitialLoader.THREAD_NAME, startup.getName());
            assertFalse(startup.isAlive());

            assertEquals(3, countByType(STARTUP_TYPE));
            assertNotNull(lastSuccessAt(STARTUP_SOURCE, STARTUP_TYPE));
            // 지역·유형도 같은 동기화로 채운다.
            assertEquals(8L, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM place_types WHERE code IN ('12','14','15','25','28','32','38','39')", Long.class));
            assertEquals("서울특별시", jdbcTemplate.queryForObject(
                    "SELECT r.name FROM attractions a JOIN regions r ON r.id = a.region_id WHERE a.external_content_id = ?",
                    String.class, STARTUP_PREFIX + "A"));
        } finally {
            jdbcTemplate.update("DELETE FROM attractions WHERE external_content_type = ?", STARTUP_TYPE);
        }
    }

    @Test
    void emptyTableRunsFullLoadAndDeactivationGuardDoesNotBlockIt() {
        SERVER.handler(pages(prefix, type, request -> null));
        // 20% 가드가 가장 엄격해도(0%) 빈 테이블 첫 적재는 비활성화 대상이 0건이라 막히지 않는다.
        double originalRatio = properties.getDeactivationMaxRatio();
        properties.setDeactivationMaxRatio(0.0);
        try {
            Outcome outcome = loader.loadIfNeeded();

            assertEquals(Decision.RAN, outcome.decision());
            assertEquals(AttractionSyncResult.Status.COMPLETED, outcome.result().status());
            assertEquals(3, outcome.result().writeCount());
            assertEquals(0, outcome.result().deactivatedCount());
            assertEquals(3, countActiveByType(type));
            assertNotNull(lastSuccessAt(source, type));
            assertTrue(SERVER.requests().stream().anyMatch(r -> r.operation().equals("ldongCode2")));
        } finally {
            properties.setDeactivationMaxRatio(originalRatio);
        }
    }

    @Test
    void existingDataSkipsWithoutCallingTourApi() {
        SERVER.handler(pages(prefix, type, request -> null));
        assertEquals(Decision.RAN, loader.loadIfNeeded().decision());
        SERVER.reset();

        Outcome outcome = loader.loadIfNeeded();

        assertEquals(Decision.ALREADY_LOADED, outcome.decision());
        assertTrue(SERVER.requests().isEmpty());
    }

    @Test
    void pendingRegionBackfillRunsOnStartEvenWhenAlreadyLoaded() {
        SERVER.handler(pages(prefix, type, request -> null));
        assertEquals(Decision.RAN, loader.loadIfNeeded().decision());
        jdbcTemplate.update("INSERT INTO attraction_sync_state (source, scope_key, updated_at)"
                + " VALUES (?, 'regionBackfill:12', NOW())", source);
        SERVER.handler(pages(prefix, type, request -> request.params().containsKey("lDongRegnCd")
                ? Response.json(TourApiMockServer.okBody(1, 2, 1, TourApiMockServer.item(prefix + "M", type, "목포", "12", "1")))
                : null));

        Outcome outcome = loader.loadIfNeeded();

        assertEquals(Decision.RAN, outcome.decision());
        assertEquals(AttractionSyncResult.Status.COMPLETED, outcome.result().status());
        assertEquals(3, outcome.result().apiCalls(), "지역 목록, 지역 다시 받기, 증분 한 번씩");
        assertEquals(4, countActiveByType(type));
        assertEquals(Decision.ALREADY_LOADED, loader.loadIfNeeded().decision());
    }

    @Test
    void localSeedRowsDoNotCountAsData() {
        long regionId = jdbcTemplate.queryForObject("SELECT id FROM regions WHERE ldong_regn_code = '11'", Long.class);
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name,"
                        + " is_active, synced_at, created_at, updated_at) VALUES (?, ?, ?, '시드', TRUE, ?, ?, ?)",
                AttractionSyncRepository.LOCAL_SEED_ID_PREFIX + prefix, type, regionId, now, now, now);
        SERVER.handler(pages(prefix, type, request -> null));

        assertEquals(Decision.RAN, loader.loadIfNeeded().decision());
    }

    @Test
    void partialLoadIsResumedOnNextStartEvenThoughTableIsNotEmpty() {
        // 2페이지에서 실패: 1페이지 행만 들어가고 범위는 한 번도 끝나지 않은 상태로 남는다.
        SERVER.handler(pages(prefix, type, request -> "2".equals(request.params().get("pageNo"))
                && !request.params().containsKey("modifiedtime") ? new Response(500, "") : null));

        Outcome first = loader.loadIfNeeded();

        assertEquals(Decision.RAN, first.decision());
        assertEquals(AttractionSyncResult.Status.PARTIAL, first.result().status());
        assertEquals(ScopeStatus.FAILED, first.result().scopes().get(0).status());
        assertEquals(2, countByType(type));
        assertNull(lastSuccessAt(source, type));

        SERVER.reset();
        SERVER.handler(pages(prefix, type, request -> null));
        Outcome second = loader.loadIfNeeded();

        assertEquals(Decision.RAN, second.decision());
        assertEquals(AttractionSyncResult.Status.COMPLETED, second.result().status());
        List<Request> full = SERVER.requests().stream()
                .filter(r -> r.operation().equals("areaBasedSyncList2") && !r.params().containsKey("modifiedtime"))
                .toList();
        assertEquals(List.of("2"), full.stream().map(r -> r.params().get("pageNo")).toList(), "resumes from the cursor");
        assertEquals(3, countByType(type));
        assertNotNull(lastSuccessAt(source, type));
    }

    @Test
    void missingServiceKeyKeepsServerRunningAndCallsNothing() {
        properties.setServiceKey("");

        Outcome outcome = loader.loadIfNeeded();

        assertEquals(Decision.NO_SERVICE_KEY, outcome.decision());
        assertTrue(SERVER.requests().isEmpty());
        assertEquals(0, countByType(type));
    }

    @Test
    void tourApiFailureIsLoggedAndRetriedOnNextStart() {
        // 인증 오류(30: 등록되지 않은 서비스 키)는 실행 전체를 멈춘다.
        SERVER.handler(request -> new Response(200, TourApiMockServer.gatewayError("30", "SERVICE_KEY_IS_NOT_REGISTERED_ERROR")));

        Outcome failed = loader.loadIfNeeded();

        assertEquals(Decision.RAN, failed.decision());
        assertEquals(AttractionSyncResult.Status.FAILED, failed.result().status());
        assertEquals(0, countByType(type));

        SERVER.reset();
        SERVER.handler(pages(prefix, type, request -> null));
        Outcome retried = loader.loadIfNeeded();

        assertEquals(Decision.RAN, retried.decision());
        assertEquals(AttractionSyncResult.Status.COMPLETED, retried.result().status());
        assertEquals(3, countByType(type));
    }

    @Test
    void runningSyncHoldsTheLockSoInitialLoadSkips() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Function<Request, Response> normal = pages(prefix, type, request -> null);
        SERVER.handler(request -> {
            entered.countDown();
            await(release);
            return normal.apply(request);
        });
        CompletableFuture<AttractionSyncResult> nightly = CompletableFuture.supplyAsync(syncService::syncAll);
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        try {
            Outcome outcome = loader.loadIfNeeded();

            assertEquals(Decision.LOCKED, outcome.decision());
        } finally {
            release.countDown();
        }
        assertEquals(AttractionSyncResult.Status.COMPLETED, nightly.get(30, TimeUnit.SECONDS).status());
        assertEquals(Decision.ALREADY_LOADED, loader.loadIfNeeded().decision());
    }

    /** 응답 항목의 관광타입은 type. ldongCode2는 서울 하나, 전체 적재는 2페이지(4건 중 지역 미상 1건 skip), 증분은 빈 응답. override가 null이 아니면 그 응답. */
    private static Function<Request, Response> pages(
            String prefix, String type, Function<Request, Response> override) {
        return request -> {
            Response overridden = override.apply(request);
            if (overridden != null) {
                return overridden;
            }
            if ("ldongCode2".equals(request.operation())) {
                return Response.json(TourApiMockServer.okBody(1, 100, 1,
                        "[{\"rnum\": 1, \"code\": \"11\", \"name\": \"서울특별시\"}]"));
            }
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            return "1".equals(request.params().get("pageNo"))
                    ? Response.json(TourApiMockServer.okBody(1, 2, 4,
                            "[" + TourApiMockServer.item(prefix + "A", type, "덕수궁", "11", "1") + ","
                                    + TourApiMockServer.item(prefix + "B", type, "해운대", "26", "1") + "]"))
                    : Response.json(TourApiMockServer.okBody(2, 2, 4,
                            "[" + TourApiMockServer.item(prefix + "C", type, "성산일출봉", "50", "1") + ","
                                    + TourApiMockServer.item(prefix + "X", type, "지역 미상", "99", "1") + "]"));
        };
    }

    private int countByType(String contentType) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_type = ?", Long.class, contentType).intValue();
    }

    private int countActiveByType(String contentType) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_type = ? AND is_active = TRUE",
                Long.class, contentType).intValue();
    }

    private Timestamp lastSuccessAt(String stateSource, String contentType) {
        List<Timestamp> values = jdbcTemplate.queryForList(
                "SELECT last_success_at FROM attraction_sync_state WHERE source = ? AND scope_key = ?",
                Timestamp.class, stateSource, "contentType:" + contentType);
        return values.isEmpty() ? null : values.get(0);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static TourApiMockServer startServer() {
        try {
            TourApiMockServer server = new TourApiMockServer();
            // 컨텍스트가 뜨자마자 시작되는 백그라운드 적재용 응답. 첫 요청을 STARTUP_GATE로 붙잡는다.
            Function<Request, Response> startup = pages(STARTUP_PREFIX, STARTUP_TYPE, request -> null);
            server.handler(request -> {
                await(STARTUP_GATE);
                return startup.apply(request);
            });
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
