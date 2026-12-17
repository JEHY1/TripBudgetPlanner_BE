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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

    @Autowired
    private AttractionSyncService syncService;

    @Autowired
    private TourApiProperties properties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Clock clock;

    private String source;
    private String prefix;
    private String originalSource;
    private int originalMaxCalls;

    @DynamicPropertySource
    static void tourApiProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.tourapi.base-url", SERVER::baseUrl);
        registry.add("ssafy.tourapi.service-key", () -> "test-service-key");
        registry.add("ssafy.tourapi.sync-enabled", () -> "false");
        registry.add("ssafy.tourapi.content-type-ids", () -> "12");
        registry.add("ssafy.tourapi.page-size", () -> "2");
        registry.add("ssafy.tourapi.max-attempts", () -> "3");
        registry.add("ssafy.tourapi.initial-backoff", () -> "PT0.001S");
        registry.add("ssafy.tourapi.max-calls-per-run", () -> "50");
    }

    @BeforeEach
    void setUp() {
        SERVER.reset();
        originalSource = properties.getSource();
        originalMaxCalls = properties.getMaxCallsPerRun();
        String id = UUID.randomUUID().toString().substring(0, 8);
        source = "TEST-" + id;
        prefix = "ITSYNC-" + id + "-";
        properties.setSource(source);
    }

    @AfterEach
    void cleanUp() {
        properties.setSource(originalSource);
        properties.setMaxCallsPerRun(originalMaxCalls);
        properties.setServiceKey("test-service-key");
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM attraction_sync_state WHERE source = ?", source);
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
                            "[" + TourApiMockServer.item(prefix + "A", "덕수궁", "11", "1") + ","
                                    + TourApiMockServer.item(prefix + "B", "해운대", "26", "1") + "]"))
                    : Response.json(TourApiMockServer.okBody(2, 2, 4,
                            "[" + TourApiMockServer.item(prefix + "C", "성산일출봉", "50", "1") + ","
                                    + TourApiMockServer.item(prefix + "X", "지역 미상", "99", "1") + "]"));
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
        assertEquals("12", a.get("external_content_type"));
        assertEquals("서울특별시 중구 세종대로 99 (정동)", a.get("address"));
        assertEquals("http://tong.visitkorea.or.kr/cms/resource/53/" + prefix + "A_image2_1.jpg", a.get("image_url"));
        assertNull(a.get("description"));
        assertEquals(Boolean.TRUE, a.get("is_active"));
        assertEquals(regionIdByCode("1"), ((Number) a.get("region_id")).longValue());
        assertEquals(placeTypeIdByCode("12"), ((Number) a.get("place_type_id")).longValue());
        assertEquals(regionIdByCode("6"), ((Number) attraction(prefix + "B").get("region_id")).longValue());
        assertEquals(regionIdByCode("39"), ((Number) attraction(prefix + "C").get("region_id")).longValue());
        assertEquals(0, count(prefix + "X"));
        assertEquals("INCR:" + today + ":1", cursor());
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM attraction_sync_state WHERE source = ?", Object.class, source));
        assertEquals(8, ((Number) jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM place_types WHERE code IN ('12','14','15','25','28','32','38','39')",
                Long.class)).intValue());

        // 두 번째 실행: 증분(오늘)에서 A가 비표출·이름 변경으로 온다. 중복 행 없이 갱신·비활성화된다.
        SERVER.reset();
        SERVER.handler(route(request -> Response.json(TourApiMockServer.okBody(1, 2, 1,
                TourApiMockServer.item(prefix + "A", "덕수궁(휴관)", "11", "0")))));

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
            return Response.json(TourApiMockServer.okBody(1, 2, 1, TourApiMockServer.item(prefix + "R", "재시도", "11", "1")));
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
                            ? "[" + TourApiMockServer.item(prefix + "P1", "첫째", "11", "1") + ","
                                    + TourApiMockServer.item(prefix + "P2", "둘째", "11", "1") + "]"
                            : TourApiMockServer.item(prefix + "P3", "셋째", "11", "1")));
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
            return Response.json(TourApiMockServer.okBody(1, 2, 1, TourApiMockServer.item(prefix + "Z", "경합", "11", "1")));
        }));

        AttractionSyncResult result = syncService.syncAll();

        assertEquals(ScopeStatus.CONFLICT, result.scopes().get(0).status());
        assertEquals(0, count(prefix + "Z"));
        assertEquals("FULL:20000101:9", cursor());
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

    private static TourApiMockServer startServer() {
        try {
            return new TourApiMockServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
