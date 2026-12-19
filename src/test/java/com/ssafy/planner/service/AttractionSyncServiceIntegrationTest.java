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

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 관광정보 동기화를 로컬 DB와 TourAPI 목 서버로 확인한다. 실제 TourAPI는 호출하지 않는다.
 * 테스트마다 고유한 source와 contentId 접두사를 써서 만든 행만 지운다.
 */
@SpringBootTest
class AttractionSyncServiceIntegrationTest {
    private static final TourApiMockServer SERVER = startServer();
    /** 비활성화가 관광타입 단위라 로컬 DB의 실제 관광지에 닿지 않도록 테스트 전용 관광타입 코드를 쓴다. */
    private static final String TEST_TYPE = "it" + UUID.randomUUID().toString().substring(0, 6);

    @Autowired
    private AttractionSyncService syncService;

    @Autowired
    private TourApiProperties properties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Clock clock;

    @Autowired
    private AttractionService attractionService;

    private String source;
    private String prefix;
    private String originalSource;
    private int originalMaxCalls;
    private double originalMaxRatio;
    private final List<Long> userIds = new java.util.ArrayList<>();

    @DynamicPropertySource
    static void tourApiProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.tourapi.base-url", SERVER::baseUrl);
        registry.add("ssafy.tourapi.service-key", () -> "test-service-key");
        registry.add("ssafy.tourapi.sync-enabled", () -> "false");
        registry.add("ssafy.tourapi.content-type-ids", () -> TEST_TYPE);
        registry.add("ssafy.tourapi.page-size", () -> "2");
        registry.add("ssafy.tourapi.max-attempts", () -> "3");
        registry.add("ssafy.tourapi.initial-backoff", () -> "PT0.001S");
        registry.add("ssafy.tourapi.max-calls-per-run", () -> "50");
        registry.add("ssafy.tourapi.full-rescan-interval-days", () -> "7");
    }

    @BeforeEach
    void setUp() {
        SERVER.reset();
        originalSource = properties.getSource();
        originalMaxCalls = properties.getMaxCallsPerRun();
        originalMaxRatio = properties.getDeactivationMaxRatio();
        String id = UUID.randomUUID().toString().substring(0, 8);
        source = "TEST-" + id;
        prefix = "ITSYNC-" + id + "-";
        properties.setSource(source);
        jdbcTemplate.update("INSERT IGNORE INTO place_types (code, name, sort_order) VALUES (?, '테스트 유형', 999)", TEST_TYPE);
    }

    @AfterEach
    void cleanUp() {
        properties.setSource(originalSource);
        properties.setMaxCallsPerRun(originalMaxCalls);
        properties.setDeactivationMaxRatio(originalMaxRatio);
        for (long userId : userIds) {
            jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (SELECT id FROM trips WHERE user_id = ?)", userId);
            jdbcTemplate.update("DELETE FROM trips WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        properties.setServiceKey("test-service-key");
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM attraction_sync_state WHERE source = ?", source);
        jdbcTemplate.update("DELETE FROM place_types WHERE code = ?", TEST_TYPE);
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Test
    void fullLoadPagesThroughAndIncrementalUpsertDeactivatesHiddenContent() {
        String today = LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE);
        SERVER.handler(route(request -> {
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            return "1".equals(request.params().get("pageNo"))
                    ? Response.json(TourApiMockServer.okBody(1, 2, 4,
                            "[" + item(prefix + "A", "덕수궁", "11", "1") + ","
                                    + item(prefix + "B", "해운대", "26", "1") + "]"))
                    : Response.json(TourApiMockServer.okBody(2, 2, 4,
                            "[" + item(prefix + "C", "성산일출봉", "50", "1") + ","
                                    + item(prefix + "X", "지역 미상", "99", "1") + "]"));
        }));

        AttractionSyncResult first = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, first.status());
        assertEquals(1, first.scopes().size());
        assertEquals(ScopeStatus.COMPLETED, first.scopes().get(0).status());
        assertEquals(4, first.readCount());
        assertEquals(3, first.writeCount());
        assertEquals(1, first.skipCount());
        List<Request> pages = SERVER.requests().stream().filter(r -> r.operation().equals("areaBasedSyncList2")).toList();
        assertEquals(List.of("1", "2", "1"), pages.stream().map(r -> r.params().get("pageNo")).toList());
        assertEquals("1", pages.get(0).params().get("showflag"));
        assertEquals(today, pages.get(2).params().get("modifiedtime"));
        assertFalse(pages.get(2).params().containsKey("showflag"));

        Map<String, Object> a = attraction(prefix + "A");
        assertEquals("덕수궁", a.get("name"));
        assertEquals(TEST_TYPE, a.get("external_content_type"));
        assertEquals("서울특별시 중구 세종대로 99 (정동)", a.get("address"));
        assertEquals("http://tong.visitkorea.or.kr/cms/resource/53/" + prefix + "A_image2_1.jpg", a.get("image_url"));
        assertNull(a.get("description"));
        assertEquals(Boolean.TRUE, a.get("is_active"));
        assertEquals(regionIdByCode("1"), ((Number) a.get("region_id")).longValue());
        assertEquals(placeTypeIdByCode(TEST_TYPE), ((Number) a.get("place_type_id")).longValue());
        assertEquals(regionIdByCode("6"), ((Number) attraction(prefix + "B").get("region_id")).longValue());
        assertEquals(regionIdByCode("39"), ((Number) attraction(prefix + "C").get("region_id")).longValue());
        assertEquals(0, count(prefix + "X"));
        assertEquals("INCR:" + today + ":1:" + today, cursor());
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM attraction_sync_state WHERE source = ?", Object.class, source));
        assertEquals(8, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM place_types WHERE code IN ('12','14','15','25','28','32','38','39')",
                Long.class)).intValue());

        // 두 번째 실행: 증분(오늘)에서 A가 비표출·이름 변경으로 온다. 중복 행 없이 갱신·비활성화된다.
        SERVER.reset();
        SERVER.handler(route(request -> Response.json(TourApiMockServer.okBody(1, 2, 1,
                item(prefix + "A", "덕수궁(휴관)", "11", "0")))));

        AttractionSyncResult second = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, second.status());
        assertEquals(1, count(prefix + "A"));
        assertEquals(3, count(prefix + "%"));
        Map<String, Object> updated = attraction(prefix + "A");
        assertEquals("덕수궁(휴관)", updated.get("name"));
        assertEquals(Boolean.FALSE, updated.get("is_active"));
        assertEquals(Boolean.TRUE, attraction(prefix + "B").get("is_active"));
    }

    @Test
    void missingServiceKeySkipsWithoutCallingTourApi() {
        properties.setServiceKey(" ");

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.SKIPPED, result.status());
        assertTrue(SERVER.requests().isEmpty());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attraction_sync_state WHERE source = ?", Long.class, source));
    }

    @Test
    void retriesTransientFailuresWithinTheLimit() {
        int[] pageCalls = {0};
        SERVER.handler(route(request -> {
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            pageCalls[0]++;
            if (pageCalls[0] == 1) {
                return new Response(503, "");
            }
            if (pageCalls[0] == 2) {
                return new Response(200, TourApiMockServer.gatewayError("05", "SERVICETIMEOUT_ERROR"));
            }
            return Response.json(TourApiMockServer.okBody(1, 2, 1, item(prefix + "R", "재시도", "11", "1")));
        }));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, result.status());
        assertEquals(3, pageCalls[0]);
        assertEquals(1, count(prefix + "R"));
    }

    @Test
    void persistentFailureStopsTheScopeAndKeepsTheCursorForTheNextRun() {
        SERVER.handler(route(request -> new Response(500, "")));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.PARTIAL, result.status());
        assertEquals(ScopeStatus.FAILED, result.scopes().get(0).status());
        assertEquals("HTTP_500", result.scopes().get(0).errorCode());
        assertEquals(3, SERVER.requests().stream().filter(r -> r.operation().equals("areaBasedSyncList2")).count());
        assertTrue(cursor().startsWith("FULL:") && cursor().endsWith(":1"));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM attraction_sync_state WHERE source = ?", Object.class, source));
    }

    @Test
    void authenticationFailureAbortsTheRunWithoutRetrying() {
        SERVER.handler(request -> new Response(200,
                TourApiMockServer.gatewayError("30", "SERVICE_KEY_IS_NOT_REGISTERED_ERROR")));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.FAILED, result.status());
        assertEquals("30", result.scopes().get(0).errorCode());
        assertEquals(1, SERVER.requests().size());
    }

    @Test
    void callBudgetStopsMidLoadAndTheNextRunResumesFromTheSavedPage() {
        properties.setMaxCallsPerRun(2);
        SERVER.handler(route(request -> {
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            String page = request.params().get("pageNo");
            return Response.json(TourApiMockServer.okBody(Integer.parseInt(page), 2, 3,
                    "1".equals(page)
                            ? "[" + item(prefix + "P1", "첫째", "11", "1") + ","
                                    + item(prefix + "P2", "둘째", "11", "1") + "]"
                            : item(prefix + "P3", "셋째", "11", "1")));
        }));

        AttractionSyncResult first = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.PARTIAL, first.status());
        assertEquals(ScopeStatus.INCOMPLETE, first.scopes().get(0).status());
        assertEquals(2, first.apiCalls());
        assertTrue(cursor().startsWith("FULL:") && cursor().endsWith(":2"));
        assertEquals(2, count(prefix + "%"));

        SERVER.requests().clear();
        properties.setMaxCallsPerRun(50);
        AttractionSyncResult second = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, second.status());
        List<Request> pages = SERVER.requests().stream().filter(r -> r.operation().equals("areaBasedSyncList2")).toList();
        assertEquals("2", pages.get(0).params().get("pageNo"));
        assertFalse(pages.get(0).params().containsKey("modifiedtime"));
        assertEquals(3, count(prefix + "%"));
    }

    @Test
    void cursorMovedByAnotherRunStopsTheScopeWithoutWriting() {
        SERVER.handler(route(request -> {
            // 페이지를 받는 동안 다른 인스턴스가 같은 범위의 커서를 옮긴 상황
            jdbcTemplate.update("UPDATE attraction_sync_state SET last_modified_cursor = 'FULL:20000101:9' WHERE source = ?",
                    source);
            return Response.json(TourApiMockServer.okBody(1, 2, 1, item(prefix + "Z", "경합", "11", "1")));
        }));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(ScopeStatus.CONFLICT, result.scopes().get(0).status());
        assertEquals(0, count(prefix + "Z"));
        assertEquals("FULL:20000101:9", cursor());
    }

    @Test
    void periodicFullRescanDeactivatesContentMissingFromTheSourceAndKeepsTripSnapshots() {
        String today = LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE);
        properties.setDeactivationMaxRatio(1.0);
        String[] fullScanIds = {"A", "B", "C"};
        SERVER.handler(route(request -> {
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            StringBuilder items = new StringBuilder("[");
            for (String id : fullScanIds) {
                if (id != null) {
                    items.append(items.length() > 1 ? "," : "")
                            .append(item(prefix + id, prefix + "관광지 " + id, "11", "1"));
                }
            }
            int total = (int) java.util.Arrays.stream(fullScanIds).filter(java.util.Objects::nonNull).count();
            return Response.json(TourApiMockServer.okBody(1, 2, total, items.append("]").toString()));
        }));
        properties.setPageSize(10);
        try {
            assertEquals(AttractionSyncResult.Status.COMPLETED, syncService.syncAll().status());
            assertEquals(3, activeCount());

            // C를 여행에 저장해 둔다(저장 당시 스냅샷).
            long attractionC = ((Number) attraction(prefix + "C").get("id")).longValue();
            long tripPlaceId = insertTripPlace(attractionC, prefix + "관광지 C", "저장 당시 주소");

            // 마지막 전체 스캔이 7일 전이면 증분을 마친 뒤 다음 실행부터 전체 재스캔을 시작한다.
            String rescanDue = LocalDate.now(clock).minusDays(7).format(DateTimeFormatter.BASIC_ISO_DATE);
            jdbcTemplate.update("UPDATE attraction_sync_state SET last_modified_cursor = ? WHERE source = ?",
                    "INCR:" + today + ":1:" + rescanDue, source);
            AttractionSyncResult scheduled = syncService.syncAll();
            assertEquals(AttractionSyncResult.Status.COMPLETED, scheduled.status());
            assertEquals("FULL:" + today + ":1", cursor());

            // 재스캔: 원본에서 C가 사라졌다.
            jdbcTemplate.update("UPDATE attractions SET synced_at = ? WHERE external_content_id LIKE ?",
                    java.sql.Timestamp.from(LocalDate.now(clock).minusDays(1).atStartOfDay(clock.getZone()).toInstant()),
                    prefix + "%");
            fullScanIds[2] = null;
            AttractionSyncResult rescan = syncService.syncAll();

            assertEquals(AttractionSyncResult.Status.COMPLETED, rescan.status());
            assertEquals(1, rescan.deactivatedCount());
            assertEquals("INCR:" + today + ":1:" + today, cursor());
            assertEquals(3, count(prefix + "%"));
            assertEquals(Boolean.FALSE, attraction(prefix + "C").get("is_active"));
            assertEquals(Boolean.TRUE, attraction(prefix + "A").get("is_active"));
            assertEquals(2, activeCount());

            // 비활성 관광지는 검색에서 빠지고 상세는 404, 저장된 여행 장소는 스냅샷을 그대로 둔다.
            assertEquals(2, attractionService.search(null, null, prefix, 0, 20).totalElements());
            org.junit.jupiter.api.Assertions.assertThrows(com.ssafy.planner.exception.ApiException.class,
                    () -> attractionService.get(attractionC));
            Map<String, Object> place = jdbcTemplate.queryForMap("SELECT * FROM trip_places WHERE id = ?", tripPlaceId);
            assertEquals(attractionC, ((Number) place.get("attraction_id")).longValue());
            assertEquals(prefix + "관광지 C", place.get("name"));
            assertEquals("저장 당시 주소", place.get("address"));
            assertNull(place.get("removed_at"));

            // C가 다시 원본에 나오면 다음 upsert에서 활성으로 돌아온다.
            fullScanIds[2] = "C";
            jdbcTemplate.update("UPDATE attraction_sync_state SET last_modified_cursor = ? WHERE source = ?",
                    "FULL:" + today + ":1", source);
            syncService.syncAll();
            assertEquals(Boolean.TRUE, attraction(prefix + "C").get("is_active"));
        } finally {
            properties.setPageSize(2);
        }
    }

    @Test
    void deactivationIsHeldWhenTooManyAttractionsAreMissing() {
        properties.setDeactivationMaxRatio(0.2);
        boolean[] truncated = {false};
        SERVER.handler(route(request -> {
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
            }
            return truncated[0]
                    ? Response.json(TourApiMockServer.okBody(1, 2, 1, item(prefix + "A", "A", "11", "1")))
                    : Response.json(TourApiMockServer.okBody(1, 2, 2,
                            "[" + item(prefix + "A", "A", "11", "1") + ","
                                    + item(prefix + "B", "B", "11", "1") + "]"));
        }));
        syncService.syncAll();
        jdbcTemplate.update("UPDATE attractions SET synced_at = ? WHERE external_content_id LIKE ?",
                java.sql.Timestamp.from(LocalDate.now(clock).minusDays(1).atStartOfDay(clock.getZone()).toInstant()),
                prefix + "%");
        jdbcTemplate.update("UPDATE attraction_sync_state SET last_modified_cursor = ? WHERE source = ?",
                "FULL:" + LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE) + ":1", source);
        truncated[0] = true;

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(0, result.deactivatedCount());
        assertEquals(Boolean.TRUE, attraction(prefix + "B").get("is_active"));
    }

    /** 광주·전남(12)과 세종(36110)은 옛 코드(29, 46, 36)로 와도 같은 지역에 저장하고, 못 찾은 코드는 요약에 경고로 남긴다. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void mergedAndLegacyRegionCodesShareARegionAndUnknownCodesAreReported(CapturedOutput output) {
        List<String> codes = List.of("12", "29", "46", "36110", "36", "99", "99", "");
        properties.setPageSize(10);
        SERVER.handler(request -> {
            if ("ldongCode2".equals(request.operation())) {
                return Response.json(TourApiMockServer.okBody(1, 100, 3, "[{\"code\": \"12\", \"name\": \"전남광주통합특별시\"},"
                        + "{\"code\": \"29\", \"name\": \"광주광역시\"}, {\"code\": \"36110\", \"name\": \"세종특별자치시\"}]"));
            }
            if (request.params().containsKey("modifiedtime")) {
                return Response.json(TourApiMockServer.okBody(1, 10, 0, null));
            }
            List<String> items = new java.util.ArrayList<>();
            for (int i = 0; i < codes.size(); i++) {
                items.add(item(prefix + i, "장소" + i, codes.get(i), "1"));
            }
            return Response.json(TourApiMockServer.okBody(1, 10, codes.size(), items.toString()));
        });

        AttractionSyncResult result;
        try {
            result = syncService.syncAll();
        } finally {
            properties.setPageSize(2);
        }

        assertEquals(AttractionSyncResult.Status.COMPLETED, result.status());
        for (int i = 0; i < 5; i++) {
            assertEquals(regionIdByCode(i < 3 ? "38" : "8"), ((Number) attraction(prefix + i).get("region_id")).longValue());
        }
        assertEquals("전남광주통합특별시", jdbcTemplate.queryForObject(
                "SELECT name FROM regions WHERE code = '38'", String.class));
        assertEquals(3, result.skipCount());
        assertEquals(Map.of("99", 2, "(none)", 1), result.unmappedRegions());
        assertTrue(output.getAll().contains("skipped 3 attractions whose region code is not mapped: {(none)=1, 99=2}"));
        assertFalse(output.getAll().contains("is not mapped to a region"));
    }

    /** 적재를 마친 뒤의 지역 다시 받기: 한도에서 멈춰도 이어서 끝내고, 관광타입 커서와 다른 관광지는 건드리지 않는다. */
    @Test
    void regionBackfillResumesWithinTheCallBudgetAndRunsOnce() {
        String today = LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE);
        properties.setDeactivationMaxRatio(1.0);
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name, is_active,"
                + " synced_at, created_at, updated_at) VALUES (?, ?, ?, '기존', TRUE, '2020-01-01', '2020-01-01', '2020-01-01')",
                prefix + "OLD", TEST_TYPE, regionIdByCode("1"));
        insertState("contentType:" + TEST_TYPE, "INCR:" + today + ":1:" + today, "2026-01-01");
        insertState("regionBackfill:12", null, null);
        properties.setMaxCallsPerRun(2);
        SERVER.handler(route(this::regionBackfillPages));

        AttractionSyncResult first = syncService.syncAll();

        assertEquals(2, first.apiCalls());
        assertEquals(AttractionSyncResult.Status.PARTIAL, first.status());
        assertEquals("regionBackfill:12", first.scopes().get(0).scopeKey());
        assertEquals(ScopeStatus.INCOMPLETE, first.scopes().get(0).status());
        assertEquals("FULL:" + today + ":2", cursor("regionBackfill:12"));

        properties.setMaxCallsPerRun(50);
        SERVER.requests().clear();
        AttractionSyncResult second = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, second.status());
        assertEquals(0, second.deactivatedCount());
        List<Request> backfill = SERVER.requests().stream().filter(r -> r.params().containsKey("lDongRegnCd")).toList();
        assertEquals(1, backfill.size());
        assertEquals("2", backfill.get(0).params().get("pageNo"));
        assertEquals("12", backfill.get(0).params().get("lDongRegnCd"));
        assertEquals("1", backfill.get(0).params().get("showflag"));
        assertFalse(backfill.get(0).params().containsKey("contentTypeId"));
        for (String id : List.of("A", "B", "C")) {
            assertEquals(regionIdByCode("38"), ((Number) attraction(prefix + id).get("region_id")).longValue());
        }
        assertEquals(0, count(prefix + "OTHER"), "동기화 대상이 아닌 관광타입은 저장하지 않는다");
        assertEquals(Boolean.TRUE, attraction(prefix + "OLD").get("is_active"));
        assertEquals("INCR:" + today + ":1:" + today, cursor("contentType:" + TEST_TYPE));

        SERVER.requests().clear();
        assertEquals(1, syncService.syncAll().scopes().size());
        assertTrue(SERVER.requests().stream().noneMatch(r -> r.params().containsKey("lDongRegnCd")));
    }

    /** 첫 적재가 진행 중일 때: 새로 채운 관광지는 이어지는 전체 스캔 끝의 비활성화 대상이 아니다. */
    @Test
    void regionBackfillDuringTheFirstLoadIsNotDeactivatedWhenTheScanEnds() {
        properties.setDeactivationMaxRatio(1.0);
        String started = LocalDate.now(clock).minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        insertState("contentType:" + TEST_TYPE, "FULL:" + started + ":2", null);
        insertState("regionBackfill:12", null, null);
        SERVER.handler(route(this::regionBackfillPages));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(AttractionSyncResult.Status.COMPLETED, result.status());
        assertEquals(0, result.deactivatedCount());
        assertEquals(4, activeCount());
    }

    /** 지역 12는 2페이지(대상 유형 3건과 다른 유형 1건), 관광타입 전체 스캔은 마지막 2페이지 1건, 증분은 빈 응답. */
    private Response regionBackfillPages(Request request) {
        if (request.params().containsKey("modifiedtime")) {
            return Response.json(TourApiMockServer.okBody(1, 2, 0, null));
        }
        if (!request.params().containsKey("lDongRegnCd")) {
            return Response.json(TourApiMockServer.okBody(2, 2, 3, item(prefix + "SEOUL", "서울", "11", "1")));
        }
        return "1".equals(request.params().get("pageNo"))
                ? Response.json(TourApiMockServer.okBody(1, 2, 4,
                        "[" + item(prefix + "A", "목포", "12", "1") + "," + item(prefix + "B", "광주 북구", "12", "1") + "]"))
                : Response.json(TourApiMockServer.okBody(2, 2, 4, "[" + item(prefix + "C", "여수", "12", "1") + ","
                        + TourApiMockServer.item(prefix + "OTHER", "zz", "다른 유형", "12", "1") + "]"));
    }

    private void insertState(String scopeKey, String cursor, String lastSuccessAt) {
        jdbcTemplate.update("INSERT INTO attraction_sync_state (source, scope_key, last_modified_cursor, last_success_at,"
                + " updated_at) VALUES (?, ?, ?, ?, NOW())", source, scopeKey, cursor, lastSuccessAt);
    }

    private String cursor(String scopeKey) {
        return jdbcTemplate.queryForObject("SELECT last_modified_cursor FROM attraction_sync_state"
                + " WHERE source = ? AND scope_key = ?", String.class, source, scopeKey);
    }

    private long activeCount() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_id LIKE ? AND is_active = TRUE",
                Long.class, prefix + "%");
    }

    private long insertTripPlace(long attractionId, String name, String address) {
        java.sql.Timestamp now = java.sql.Timestamp.from(clock.instant());
        String loginId = prefix + "user";
        jdbcTemplate.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                loginId, "not-a-real-hash", "it", now, now);
        long userId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE login_id = ?", Long.class, loginId);
        userIds.add(userId);
        LocalDate start = LocalDate.now(clock).plusDays(10);
        jdbcTemplate.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, initial_budget, created_at,"
                        + " updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                userId, prefix + "trip", java.sql.Date.valueOf(start), java.sql.Date.valueOf(start.plusDays(1)),
                10_000L, 10_000L, now, now);
        long tripId = jdbcTemplate.queryForObject("SELECT id FROM trips WHERE user_id = ?", Long.class, userId);
        jdbcTemplate.update("INSERT INTO trip_places (trip_id, attraction_id, name, address, created_at, updated_at)"
                + " VALUES (?, ?, ?, ?, ?, ?)", tripId, attractionId, name, address, now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM trip_places WHERE trip_id = ?", Long.class, tripId);
    }

    /** 지역(ldongCode2)은 공통 응답으로 처리하고 나머지는 주어진 handler로 보낸다. */
    private static Function<Request, Response> route(Function<Request, Response> pages) {
        return request -> "ldongCode2".equals(request.operation())
                ? Response.json(TourApiMockServer.okBody(1, 100, 1, "[{\"rnum\": 1, \"code\": \"11\", \"name\": \"서울특별시\"}]"))
                : pages.apply(request);
    }

    private Map<String, Object> attraction(String contentId) {
        return jdbcTemplate.queryForMap("SELECT * FROM attractions WHERE external_content_id = ?", contentId);
    }

    private int count(String contentIdPattern) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_id LIKE ?", Long.class, contentIdPattern).intValue();
    }

    private String cursor() {
        return jdbcTemplate.queryForObject(
                "SELECT last_modified_cursor FROM attraction_sync_state WHERE source = ?", String.class, source);
    }

    private long regionIdByCode(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM regions WHERE code = ?", Long.class, code);
    }

    private long placeTypeIdByCode(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM place_types WHERE code = ?", Long.class, code);
    }

    private static String item(String contentId, String title, String lDongRegnCd, String showflag) {
        return TourApiMockServer.item(contentId, TEST_TYPE, title, lDongRegnCd, showflag);
    }

    private static TourApiMockServer startServer() {
        try {
            return new TourApiMockServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
