package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.repository.PerformanceRepository;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 공연 검색, 상세, 담기(결정 D46). 제공처는 목 서버다. */
@ExtendWith(OutputCaptureExtension.class)
class PerformanceApiIntegrationTest extends ApiIntegrationTestSupport {
    private static final String KEY = "it-secret/key+0123==";
    private static final int VIEW_LIMIT = 3;
    private static final TourApiMockServer SERVER = startServer();

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private PerformanceProperties properties;

    @Autowired
    private PerformanceRepository performances;

    private String prefix;
    private int sequence;

    @DynamicPropertySource
    static void performanceProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.performance.enabled", () -> "true");
        registry.add("ssafy.performance.service-key", () -> KEY);
        registry.add("ssafy.performance.base-url", SERVER::baseUrl);
        registry.add("ssafy.performance.call-timeout", () -> "PT0.7S");
        registry.add("ssafy.performance.call-gap", () -> "PT0S");
        registry.add("ssafy.performance.rate-limit-backoff", () -> "PT0.01S");
        registry.add("ssafy.performance.max-detail-view-calls-per-day", () -> VIEW_LIMIT);
    }

    @BeforeEach
    void setUp() throws Exception {
        // 기동할 때 이어 받는 스레드가 목 서버를 부르는 동안에는 시작하지 않는다
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("performance-sync")) {
                thread.join(10_000);
            }
        }
        SERVER.reset();
        prefix = "it" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE counter_key LIKE 'CULTURE:%'");
    }

    @AfterEach
    void deletePerformances() {
        jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (SELECT id FROM trips WHERE user_id = ?)", userId);
        jdbcTemplate.update("DELETE FROM performances WHERE external_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE counter_key LIKE 'CULTURE:%'");
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Test
    void sortsByAmountThenUnreadableThenUnchecked() throws Exception {
        play("아직", 1, 1, null, null);
        play("모름", 1, 1, "홈페이지 참조", "UNKNOWN");
        play("3만", 1, 1, "전석 30,000원", "PAID");
        play("1만 나중", 3, 3, "전석 10,000원", "PAID");
        play("1만 먼저", 1, 3, "전석 10,000원", "PAID");
        play("무료", 1, 1, "무료", "FREE");

        search(1, 14).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].name", contains(
                        prefix + "무료", prefix + "1만 먼저", prefix + "1만 나중", prefix + "3만", prefix + "모름",
                        prefix + "아직")))
                .andExpect(jsonPath("$.items[0].priceState").value("FREE"))
                .andExpect(jsonPath("$.items[0].sortAmount").value(0))
                .andExpect(jsonPath("$.items[4].priceState").value("UNKNOWN"))
                .andExpect(jsonPath("$.items[4].sortAmount").isEmpty())
                .andExpect(jsonPath("$.items[5].priceState").value("UNCHECKED"))
                .andExpect(jsonPath("$.totalElements").value(6))
                .andExpect(jsonPath("$.unknownCount").value(1))
                .andExpect(jsonPath("$.uncheckedCount").value(1))
                .andExpect(jsonPath("$.coverage").value("PARTIAL"));
        // 검색은 외부를 부르지 않는다
        assertTrue(SERVER.requests().isEmpty());

        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer).param("keyword", prefix)
                        .param("from", day(1)).param("to", day(14)).param("page", "1").param("size", "4"))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    @Test
    void includesPerformancesThatTouchThePeriod() throws Exception {
        play("전날 끝", 1, 4, null, null);
        play("첫날 끝", 1, 5, null, null);
        play("전체", 1, 20, null, null);
        play("마지막 날 시작", 7, 9, null, null);
        play("다음 날 시작", 8, 9, null, null);

        search(5, 7).andExpect(jsonPath("$.items[*].name",
                contains(prefix + "전체", prefix + "첫날 끝", prefix + "마지막 날 시작")));

        // 지난 날이 섞인 기간은 오늘부터 찾는다
        play("어제 끝", -3, -1, null, null);
        play("오늘 끝", -3, 0, null, null);
        search(-3, 0).andExpect(jsonPath("$.items[*].name", contains(prefix + "오늘 끝")));
    }

    @Test
    void filtersByRegionAndHidesUnconfirmedPerformances() throws Exception {
        long gwangju = regionId("38");
        long inGwangju = play("목포 공연", 1, 1, null, null);
        jdbcTemplate.update("UPDATE performances SET region_id = ? WHERE id = ?", gwangju, inGwangju);
        play("지역 모름", 1, 1, null, null);
        long justMissing = play("방금 빠짐", 1, 1, null, null);
        long gone = play("오래 빠짐", 1, 1, null, null);
        missingSince(justMissing, Duration.ofHours(23));
        missingSince(gone, Duration.ofHours(25));

        search(1, 1).andExpect(jsonPath("$.totalElements").value(3));
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer).param("keyword", prefix)
                        .param("from", day(1)).param("to", day(1)).param("regionId", Long.toString(gwangju)))
                .andExpect(jsonPath("$.items[*].id", contains(Long.toString(inGwangju))))
                .andExpect(jsonPath("$.items[0].regionId").value(Long.toString(gwangju)));
        detail(gone).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNCONFIRMED"));
        assertEquals(1, SERVER.requests().size());
    }

    @Test
    void treatsWildcardsInTheKeywordAsText() throws Exception {
        play("100% 콘서트", 1, 1, null, null);
        play("100회 콘서트", 1, 1, null, null);

        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer).param("keyword", prefix + "100%")
                        .param("from", day(1)).param("to", day(1)))
                .andExpect(jsonPath("$.items[*].name", contains(prefix + "100% 콘서트")));
    }

    @Test
    void validatesTheSearch() throws Exception {
        for (int[] period : new int[][] {{5, 4}, {1, 15}, {-3, -1}, {360, 366}}) {
            search(period[0], period[1]).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        search(352, 365).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer)
                        .param("from", "2026-13-01").param("to", day(1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer).param("from", day(1)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer)
                        .param("from", day(1)).param("to", day(1)).param("regionId", "x"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REGION"));
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer)
                        .param("from", day(1)).param("to", day(1)).param("size", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer)
                        .param("from", day(1)).param("to", day(1)).param("keyword", "가".repeat(101)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/performances").param("from", day(1)).param("to", day(1)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshesAnOldFeeAndKeepsItWhenTheProviderFails(CapturedOutput output) throws Exception {
        long id = play("공연", 1, 1, null, null);
        SERVER.handler(request -> answer(request.params().get("seq"),
                "&lt;b&gt;성인&lt;/b&gt; 5,000원 / 어린이 2,000원", "https://tickets.example.com/1"));

        detail(id).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.fee.text").value("성인 5,000원 / 어린이 2,000원"))
                .andExpect(jsonPath("$.fee.priceState").value("PAID"))
                .andExpect(jsonPath("$.fee.sortAmount").value(5000))
                .andExpect(jsonPath("$.fee.suggestedAmount").value(5000))
                .andExpect(jsonPath("$.fee.suggestions[1].label").value("어린이"))
                .andExpect(jsonPath("$.fee.freshness").value("FRESH"))
                .andExpect(jsonPath("$.linkUrl").value("https://tickets.example.com/1"));
        detail(id).andExpect(status().isOk());
        assertEquals(1, SERVER.requests().size());

        // 하루가 지났고 제공처가 답하지 않으면 전에 받은 안내를 준다
        jdbcTemplate.update("UPDATE performances SET detail_checked_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(25))), id);
        SERVER.handler(request -> new Response(500, ""));
        detail(id).andExpect(status().isOk())
                .andExpect(jsonPath("$.fee.sortAmount").value(5000))
                .andExpect(jsonPath("$.fee.freshness").value("SAVED"));

        // 하루 한도를 다 쓰면 외부를 부르지 않고 같은 답을 준다
        detail(id).andExpect(status().isOk());
        assertEquals(VIEW_LIMIT, SERVER.requests().size());
        detail(id).andExpect(status().isOk()).andExpect(jsonPath("$.fee.freshness").value("SAVED"));
        assertEquals(VIEW_LIMIT, SERVER.requests().size());
        assertFalse(output.getAll().contains("it-secret"));
    }

    @Test
    void dropsUnsafeLinksAndDoesNotCallForEndedPerformances() throws Exception {
        long id = play("공연", 1, 1, null, null);
        SERVER.handler(request -> answer(request.params().get("seq"), "홈페이지 참조", "javascript:alert(1)"));
        detail(id).andExpect(jsonPath("$.linkUrl").isEmpty())
                .andExpect(jsonPath("$.fee.priceState").value("UNKNOWN"))
                .andExpect(jsonPath("$.fee.suggestedAmount").isEmpty())
                .andExpect(jsonPath("$.fee.suggestions", hasSize(0)));
        SERVER.requests().clear();

        detail(play("끝난 공연", -5, -1, null, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.fee.priceState").value("UNCHECKED"))
                .andExpect(jsonPath("$.fee.freshness").isEmpty());
        assertTrue(SERVER.requests().isEmpty());
        detail(Long.MAX_VALUE).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/performances/x").header("Authorization", bearer))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void doesNotHoldDatabaseConnectionsWhileWaitingForTheProvider() throws Exception {
        List<Long> ids = List.of(play("가", 1, 1, null, null), play("나", 1, 1, null, null), play("다", 1, 1, null, null));
        AtomicInteger busiest = new AtomicInteger();
        SERVER.handler(request -> {
            sleep(300);
            busiest.accumulateAndGet(dataSource.getHikariPoolMXBean().getActiveConnections(), Math::max);
            return answer(request.params().get("seq"), "무료", null);
        });

        together(ids.stream().map(id -> (Callable<Integer>) () ->
                detail(id).andReturn().getResponse().getStatus()).toList())
                .forEach(status -> assertEquals(200, status));

        assertEquals(0, busiest.get());
    }

    @Test
    void savesAPerformanceAndItsBudget() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        long id = play("공연", 1, 2, "전석 10,000원", "PAID");
        String key = UUID.randomUUID().toString();
        String body = "{\"performanceId\":\"" + id + "\"}";

        String created = add(bearer, tripId, key, body).andExpect(status().isCreated())
                .andExpect(header().string("ETag", quoted(tripVersion(tripId))))
                .andExpect(jsonPath("$.performanceId").value(Long.toString(id)))
                .andExpect(jsonPath("$.attractionId").isEmpty())
                .andExpect(jsonPath("$.name").value(prefix + "공연"))
                .andExpect(jsonPath("$.address").value("극장"))
                .andExpect(jsonPath("$.imageUrl").isEmpty())
                .andExpect(jsonPath("$.plannedCost").isEmpty())
                .andReturn().getResponse().getContentAsString();
        long version = tripVersion(tripId);
        // 같은 키는 같은 답, 새 키는 이미 담긴 장소
        assertEquals(created, add(bearer, tripId, key, body).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        add(bearer, tripId, null, body).andExpect(status().isOk());
        assertEquals(version, tripVersion(tripId));
        assertEquals(1, places(tripId));

        String place = "/api/v1/trips/" + tripId + "/places/"
                + jdbcTemplate.queryForObject("SELECT id FROM trip_places WHERE trip_id = ?", Long.class, tripId);
        mockMvc.perform(put(place + "/budget").header("Authorization", bearer)
                        .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"plannedCost\":20000}"))
                .andExpect(status().isOk());

        // 끝나거나 확인되지 않아도 담은 장소와 예산은 그대로다
        jdbcTemplate.update("UPDATE performances SET start_date = ?, end_date = ? WHERE id = ?",
                Date.valueOf(today().minusDays(3)), Date.valueOf(today().minusDays(1)), id);
        missingSince(id, Duration.ofDays(3));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/places").header("Authorization", bearer))
                .andExpect(jsonPath("$[0].performanceId").value(Long.toString(id)))
                .andExpect(jsonPath("$[0].plannedCost").value(20000));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header("Authorization", bearer))
                .andExpect(jsonPath("$.places[0].plannedCost").value(20000));
        add(bearer, tripId, null, body).andExpect(status().isOk());

        // 뺀 뒤에는 지금 담을 수 있는 공연만 되살린다
        mockMvc.perform(delete(place).header("Authorization", bearer)
                .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId)))).andExpect(status().is2xxSuccessful());
        add(bearer, tripId, null, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_AVAILABLE"));
        jdbcTemplate.update("UPDATE performances SET end_date = ?, missing_since = NULL WHERE id = ?",
                Date.valueOf(today()), id);
        add(bearer, tripId, null, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.removedAt").isEmpty());
        assertEquals(1, places(tripId));
        assertTrue(SERVER.requests().isEmpty());
    }

    @Test
    void addsOnceWhenTheSamePerformanceArrivesTogether() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        long id = play("공연", 1, 2, null, null);
        Callable<Integer> add = () -> add(bearer, tripId, null, "{\"performanceId\":\"" + id + "\"}")
                .andReturn().getResponse().getStatus();

        List<Integer> statuses = together(List.of(add, add, add, add));

        assertEquals(List.of(200, 200, 200, 201), statuses.stream().sorted().toList());
        assertEquals(1, places(tripId));
    }

    @Test
    void rejectsWrongRequestsAndOtherPeoplesTrips() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        long id = play("공연", 1, 2, null, null);

        add(otherBearer, tripId, null, "{\"performanceId\":\"" + id + "\"}").andExpect(status().isNotFound());
        for (String wrong : List.of("\"x\"", "\"0\"", "1", "{}")) {
            add(bearer, tripId, null, "{\"performanceId\":" + wrong + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_PERFORMANCE_ID"));
        }
        add(bearer, tripId, null, "{\"performanceId\":\"" + Long.MAX_VALUE + "\"}").andExpect(status().isNotFound());
        add(bearer, tripId, null, "{\"performanceId\":\"" + id + "\",\"attractionId\":\"1\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("performanceId"));
        assertEquals(0, places(tripId));
    }

    /** 완료하면 버전도 오르고, 버전을 받는 쓰기는 버전을 먼저 본다. */
    @Test
    void aCompletedTripAnswersAnOldVersionWith412() throws Exception {
        long tripId = insertTrip(userId, today(), today().plusDays(1));
        long id = play("공연", 0, 1, null, null);
        String body = "{\"performanceId\":\"" + id + "\"}";
        add(bearer, tripId, null, body).andExpect(status().isCreated());
        String trip = "/api/v1/trips/" + tripId;
        long placeId = jdbcTemplate.queryForObject("SELECT id FROM trip_places WHERE trip_id = ?", Long.class, tripId);
        long before = tripVersion(tripId);
        mockMvc.perform(post(trip + "/complete").header("Authorization", bearer)).andExpect(status().isOk());
        long after = tripVersion(tripId);
        assertTrue(after > before);

        for (long version : new long[] {before, after}) {
            int expected = version == before ? 412 : 409;
            String code = version == before ? "VERSION_CONFLICT" : "TRIP_COMPLETED";
            for (var request : List.of(
                    put(trip + "/places/" + placeId + "/budget").content("{\"plannedCost\":1}"),
                    put(trip + "/budget").content(
                            "{\"budget\":1,\"commonCosts\":{\"transport\":null,\"lodging\":null,\"etc\":null}}"),
                    post(trip + "/budget/transport-additions")
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .content("{\"items\":[{\"mode\":\"TRAIN\",\"source\":\"MANUAL\",\"amount\":1}]}"))) {
                mockMvc.perform(request.header("Authorization", bearer)
                                .header(HttpHeaders.IF_MATCH, quoted(version)).contentType(MediaType.APPLICATION_JSON))
                        .andExpect(status().is(expected)).andExpect(jsonPath("$.code").value(code));
            }
        }
        // 담기에는 If-Match가 없다
        add(bearer, tripId, null, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
    }

    @Test
    void attractionsKeepWorkingAsBefore() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        long performanceId = play("공연", 1, 2, null, null);
        long attractionId = attraction();
        // 두 번호가 같아도 다른 장소다
        jdbcTemplate.update("UPDATE performances SET id = ? WHERE id = ?", attractionId, performanceId);

        add(bearer, tripId, null, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("attractionId"));
        add(bearer, tripId, null, "{\"attractionId\":null}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ATTRACTION_ID"));
        add(bearer, tripId, null, "{\"attractionId\":\"x\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ATTRACTION_ID"));
        String key = UUID.randomUUID().toString();
        String body = "{\"attractionId\":\"" + attractionId + "\"}";
        add(bearer, tripId, key, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.attractionId").value(Long.toString(attractionId)))
                .andExpect(jsonPath("$.performanceId").isEmpty());
        add(bearer, tripId, key, body).andExpect(status().isCreated());
        add(bearer, tripId, null, body).andExpect(status().isOk());
        // 같은 키로 공연을 보내면 다른 요청이다
        add(bearer, tripId, key, "{\"performanceId\":\"" + attractionId + "\"}").andExpect(status().isConflict());
        add(bearer, tripId, null, "{\"performanceId\":\"" + attractionId + "\"}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.attractionId").isEmpty());
        assertEquals(2, places(tripId));
    }

    @Test
    void reportsTheSourceAndHidesTheKey() throws Exception {
        mockMvc.perform(get("/api/v1/price-sources").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transport", hasSize(4)))
                .andExpect(jsonPath("$.performance.status").value("AVAILABLE"));
        assertFalse(properties.toString().contains("it-secret"));
        assertNull(performances.find(Long.MAX_VALUE).orElse(null));
    }

    private long play(String name, int startIn, int endIn, String priceText, String priceState) {
        String externalId = prefix + sequence++;
        Timestamp now = Timestamp.from(Instant.now());
        Long amount = priceState == null || priceState.equals("UNKNOWN") ? null
                : priceState.equals("FREE") ? 0L : Long.parseLong(priceText.replaceAll("[^0-9]", ""));
        jdbcTemplate.update(
                """
                INSERT INTO performances (external_id, name, venue_name, start_date, end_date, price_text, price_state,
                                          sort_amount, detail_checked_at, last_seen_at, created_at, updated_at)
                VALUES (?, ?, '극장', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                externalId, prefix + name, Date.valueOf(today().plusDays(startIn)),
                Date.valueOf(today().plusDays(endIn)), priceText, priceState, amount,
                priceState == null ? null : now, now, now, now);
        return jdbcTemplate.queryForObject("SELECT id FROM performances WHERE external_id = ?", Long.class, externalId);
    }

    private long attraction() {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, region_id, name, synced_at, created_at,"
                + " updated_at) VALUES (?, ?, '관광지', ?, ?, ?)", prefix + "a", regionId("38"), now, now, now);
        // 자동 증가 번호가 공연 번호와 겹치지 않게 크게 잡는다
        long id = 9_000_000_000L + Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), 1_000_000L);
        jdbcTemplate.update("UPDATE attractions SET id = ? WHERE external_content_id = ?", id, prefix + "a");
        return id;
    }

    private long regionId(String code) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM regions WHERE code = ? AND parent_id IS NULL", Long.class, code);
    }

    private void missingSince(long id, Duration ago) {
        jdbcTemplate.update("UPDATE performances SET missing_since = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(ago)), id);
    }

    private int places(long tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_places WHERE trip_id = ?", Integer.class, tripId);
    }

    private ResultActions search(int from, int to) throws Exception {
        return mockMvc.perform(get("/api/v1/performances").header("Authorization", bearer)
                .param("keyword", prefix).param("from", day(from)).param("to", day(to)));
    }

    private ResultActions detail(long id) throws Exception {
        return mockMvc.perform(get("/api/v1/performances/" + id).header("Authorization", bearer));
    }

    private ResultActions add(String authorization, long tripId, String key, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/trips/" + tripId + "/places").header("Authorization", authorization)
                .header("Idempotency-Key", key == null ? UUID.randomUUID().toString() : key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String day(int days) {
        LocalDate date = today().plusDays(days);
        return date.toString();
    }

    private static Response answer(String seq, String price, String url) {
        return new Response(200, "<response><header><resultCode>00</resultCode></header><body><items><item><seq>" + seq
                + "</seq><price>" + price + "</price>" + (url == null ? "<url/>" : "<url>" + url + "</url>")
                + "</item></items></body></response>");
    }

    private static <T> List<T> together(List<Callable<T>> tasks) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(tasks.size())) {
            List<T> results = new ArrayList<>();
            for (Future<T> future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static TourApiMockServer startServer() {
        try {
            return new TourApiMockServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
