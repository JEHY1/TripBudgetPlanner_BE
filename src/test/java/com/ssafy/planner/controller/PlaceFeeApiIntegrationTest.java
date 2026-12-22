package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Request;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.service.PlaceFeeService;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

/** 담은 장소의 입장료 안내(결정 D47). TourAPI는 목 서버다. */
@ExtendWith(OutputCaptureExtension.class)
class PlaceFeeApiIntegrationTest extends ApiIntegrationTestSupport {
    private static final String KEY = "it-secret/key+0123==";
    private static final int USER_LIMIT = 15;
    /** 이 표시로 시작하는 글은 따옴표 없이 JSON 값 그대로 응답한다. */
    private static final String RAW = "raw:";
    private static final TourApiMockServer SERVER = startServer();

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private TourApiProperties properties;

    @Autowired
    private DailyCallCounterRepository counters;

    @Autowired
    private PlaceFeeService service;

    /** 장소의 외부 번호별 요금 글. 없으면 빈 응답이다. */
    private final Map<String, String> texts = new ConcurrentHashMap<>();
    private String prefix;
    private String originalSource;
    private long tripId;

    @DynamicPropertySource
    static void tourApiProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.tourapi.fee-enabled", () -> "true");
        registry.add("ssafy.tourapi.service-key", () -> KEY);
        registry.add("ssafy.tourapi.base-url", SERVER::baseUrl);
        registry.add("ssafy.tourapi.sync-enabled", () -> "false");
    }

    @BeforeEach
    void setUp() {
        SERVER.reset();
        SERVER.handler(this::answer);
        originalSource = properties.getSource();
        prefix = "ITFEE-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        properties.setSource(prefix);
        properties.setFeeRetryInterval(Duration.ZERO);
        tripId = insertTrip(userId, day(1), day(5));
    }

    @AfterEach
    void deleteAttractions() {
        properties.setSource(originalSource);
        properties.setFeeMaxCallsPerDay(40);
        properties.setFeeRetryInterval(Duration.ofMinutes(10));
        jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (SELECT id FROM trips WHERE user_id IN (?, ?))",
                userId, otherUserId);
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM performances WHERE external_id LIKE ?", performancePrefix() + "%");
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE counter_key LIKE ?", prefix + "%");
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Test
    void sortsEveryKindOfSavedPlaceAndTellsFreeFromUnknown() throws Exception {
        save("모름", "14", "공연 별로 상이함");
        save("빈 안내", "12", null);
        save("미술관", "14", "3,000원※ 무료 : 만 24세 이하");
        long festival = save("축제", "15", "- 온라인 예매 8,000원- 현장 구매 10,000원※ 무료- 초등학생 이하");
        run(festival, 0, 3);
        save("공원", "12", "무료");
        long later = save("나중 축제", "15", "무료");
        run(later, 10, 12);
        performance("연극", 2, 2, "전석 5,000원", Duration.ofHours(1));
        performance("안 받은 공연", 2, 2, null, null);

        fees(1, 5).andExpect(status().isOk())
                .andExpect(jsonPath("$.retryAfterSeconds").isEmpty())
                .andExpect(jsonPath("$.items[*].name", contains(
                        "공원", "미술관", "연극", "축제", "모름", "빈 안내", "안 받은 공연", "나중 축제")))
                .andExpect(jsonPath("$.items[*].fee.priceState", contains(
                        "FREE", "PAID", "PAID", "PAID", "UNKNOWN", "UNKNOWN", "UNCHECKED", "UNCHECKED")))
                .andExpect(jsonPath("$.items[0].fee.sortAmount").value(0))
                .andExpect(jsonPath("$.items[1].fee.suggestedAmount").value(3000))
                .andExpect(jsonPath("$.items[1].fee.text").value("3,000원\n※ 무료 : 만 24세 이하"))
                .andExpect(jsonPath("$.items[1].fee.freshness").value("FRESH"))
                .andExpect(jsonPath("$.items[1].startDate").isEmpty())
                .andExpect(jsonPath("$.items[2].performanceId").isNotEmpty())
                .andExpect(jsonPath("$.items[2].attractionId").isEmpty())
                .andExpect(jsonPath("$.items[2].feeState").value("READY"))
                .andExpect(jsonPath("$.items[3].fee.sortAmount").value(8000))
                .andExpect(jsonPath("$.items[3].fee.suggestedAmount").isEmpty())
                .andExpect(jsonPath("$.items[3].fee.suggestions", hasSize(2)))
                .andExpect(jsonPath("$.items[3].startDate").value(day(0).toString()))
                .andExpect(jsonPath("$.items[4].fee.sortAmount").isEmpty())
                .andExpect(jsonPath("$.items[4].fee.text").value("공연 별로 상이함"))
                .andExpect(jsonPath("$.items[5].fee.text").isEmpty())
                .andExpect(jsonPath("$.items[5].fee.checkedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[6].feeState").value("SKIPPED"))
                .andExpect(jsonPath("$.items[7].availability").value("OUTSIDE_PERIOD"))
                .andExpect(jsonPath("$.items[7].feeState").value("SKIPPED"));
        assertEquals(5, SERVER.requests().size(), "기간 밖 축제와 공연은 부르지 않는다");
        assertEquals(5, counters.count(prefix + ":FEE", today()));

        fees(1, 5).andExpect(jsonPath("$.items[0].feeState").value("READY"));
        assertEquals(5, SERVER.requests().size(), "저장된 안내를 다시 쓴다");
    }

    @Test
    void keepsEndedUnknownAndClosedPlacesWithoutCallingForThem() throws Exception {
        long ended = save("끝난 축제", "15", "무료");
        run(ended, -5, -1);
        save("날짜 모르는 축제", "15", "5,000원");
        long closed = save("제공이 끝난 곳", "14", "무료");
        jdbcTemplate.update("UPDATE attractions SET is_active = FALSE WHERE id = ?", closed);
        save("레포츠", "28", "무료");
        save("유형 없음", null, "무료");

        fees(0, 5).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(5)))
                .andExpect(jsonPath("$.items[?(@.name=='끝난 축제')].availability").value("OUTSIDE_PERIOD"))
                .andExpect(jsonPath("$.items[?(@.name=='끝난 축제')].feeState").value("SKIPPED"))
                .andExpect(jsonPath("$.items[?(@.name=='날짜 모르는 축제')].availability").value("DATES_UNKNOWN"))
                .andExpect(jsonPath("$.items[?(@.name=='날짜 모르는 축제')].fee.sortAmount").value(5000))
                .andExpect(jsonPath("$.items[?(@.name=='제공이 끝난 곳')].availability").value("UNCONFIRMED"))
                .andExpect(jsonPath("$.items[?(@.name=='제공이 끝난 곳')].feeState").value("SKIPPED"))
                .andExpect(jsonPath("$.items[?(@.name=='레포츠')].feeState").value("NOT_SUPPORTED"))
                .andExpect(jsonPath("$.items[?(@.name=='유형 없음')].feeState").value("NOT_SUPPORTED"));

        assertEquals(1, SERVER.requests().size());
        assertEquals("detailIntro2", SERVER.requests().get(0).operation());
        fee(ended).andExpect(status().isOk()).andExpect(jsonPath("$.feeState").value("SKIPPED"))
                .andExpect(jsonPath("$.fee.priceState").value("UNCHECKED"));
        assertEquals(1, SERVER.requests().size());
        assertEquals(5, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_places WHERE trip_id = ? AND removed_at IS NULL", Integer.class, tripId));
    }

    @Test
    void validatesThePeriodAndHidesOtherTrips() throws Exception {
        fees(3, 2).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].code").value("RANGE"));
        fees(1, 15).andExpect(status().isBadRequest());
        fees(-3, -1).andExpect(status().isBadRequest());
        fees(360, 366).andExpect(status().isBadRequest());
        fees(-3, 1).andExpect(status().isOk()).andExpect(jsonPath("$.from").value(day(0).toString()));
        mockMvc.perform(get(path()).header(HttpHeaders.AUTHORIZATION, bearer).param("from", "2026-13-01")
                .param("to", day(1).toString())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_DATE"));
        mockMvc.perform(get(path()).header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isBadRequest());

        long attraction = save("미술관", "14", "무료");
        mockMvc.perform(get(path()).header(HttpHeaders.AUTHORIZATION, otherBearer)
                        .param("from", day(1).toString()).param("to", day(2).toString()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path()).param("from", day(1).toString()).param("to", day(2).toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/attractions/" + attraction + "/fee")).andExpect(status().isUnauthorized());
        fee(9_999_999_999L).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/attractions/x/fee").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        assertTrue(SERVER.requests().isEmpty());
    }

    @Test
    void fetchesFivePerRequestAndContinuesOnTheNextOne() throws Exception {
        for (int i = 0; i < 7; i++) {
            save("장소" + i, "14", (i + 1) + ",000원");
        }
        fees(1, 2).andExpect(jsonPath("$.retryAfterSeconds").value(1))
                .andExpect(jsonPath("$.items[?(@.feeState=='READY')]", hasSize(5)))
                .andExpect(jsonPath("$.items[?(@.feeState=='PENDING')]", hasSize(2)));
        fees(1, 2).andExpect(jsonPath("$.retryAfterSeconds").isEmpty())
                .andExpect(jsonPath("$.items[?(@.feeState=='READY')]", hasSize(7)));
        assertEquals(7, SERVER.requests().size());
    }

    @Test
    void completedTripCanBeReadAndBudgetChangesOnlyByTheUser() throws Exception {
        long attraction = save("미술관", "14", "3,000원");
        long version = tripVersion(tripId);
        fees(1, 2).andExpect(status().isOk());
        assertNull(plannedCost(attraction));
        assertEquals(version, tripVersion(tripId));

        long placeId = jdbcTemplate.queryForObject(
                "SELECT id FROM trip_places WHERE attraction_id = ?", Long.class, attraction);
        mockMvc.perform(put("/api/v1/trips/" + tripId + "/places/" + placeId + "/budget")
                        .header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"plannedCost\":3000}"))
                .andExpect(status().isOk());
        assertEquals(3000L, plannedCost(attraction));

        jdbcTemplate.update("UPDATE trips SET completed_at = NOW(3) WHERE id = ?", tripId);
        fees(1, 2).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].fee.sortAmount").value(3000));
    }

    @Test
    void failuresShowStoredTextAndStopAfterThree() throws Exception {
        long old = save("오래된 안내", "14", "9,000원");
        store(old, "2,000원", Duration.ofDays(31));
        long fresh = save("새 안내", "14", "9,000원");
        store(fresh, "1,000원", Duration.ofDays(29));
        long emptyOld = save("안내 없음", "14", "4,000원");
        store(emptyOld, null, Duration.ofDays(8));
        for (int i = 0; i < 3; i++) {
            save("장애" + i, "12", "무료");
        }
        SERVER.handler(request -> new Response(503, ""));

        fees(1, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("새 안내"))
                .andExpect(jsonPath("$.items[0].feeState").value("READY"))
                .andExpect(jsonPath("$.items[1].name").value("오래된 안내"))
                .andExpect(jsonPath("$.items[1].feeState").value("FAILED"))
                .andExpect(jsonPath("$.items[1].fee.freshness").value("SAVED"))
                .andExpect(jsonPath("$.items[1].fee.sortAmount").value(2000))
                .andExpect(jsonPath("$.items[?(@.feeState=='FAILED')]", hasSize(5)));
        assertEquals(3, SERVER.requests().size());
        fee(old).andExpect(status().isOk()).andExpect(jsonPath("$.feeState").value("FAILED"))
                .andExpect(jsonPath("$.fee.text").value("2,000원"));

        SERVER.handler(this::answer);
        fee(old).andExpect(jsonPath("$.feeState").value("READY")).andExpect(jsonPath("$.fee.sortAmount").value(9000));
        fee(emptyOld).andExpect(jsonPath("$.fee.sortAmount").value(4000));
    }

    /** 요금 칸이 글이 아니면 그 장소만 실패다. */
    @Test
    void unreadableFeeFieldFailsOnlyThatPlace() throws Exception {
        Map<String, String> fields = Map.of("배열", "[\"5,000원\"]", "객체", "{\"a\": 1}", "숫자", "3000", "null", "null");
        for (String type : List.of("12", "14", "15")) {
            tripId = insertTrip(userId, day(1), day(5));
            for (Map.Entry<String, String> field : fields.entrySet()) {
                texts.put(externalId(save(field.getKey(), type, null)), RAW + field.getValue());
            }
            save("정상", type, "2,000원");

            fees(1, 2).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(5)))
                    .andExpect(jsonPath("$.items[0].name").value("정상"))
                    .andExpect(jsonPath("$.items[0].fee.sortAmount").value(2000))
                    .andExpect(jsonPath("$.items[?(@.name=='배열')].feeState").value("FAILED"))
                    .andExpect(jsonPath("$.items[?(@.name=='배열')].fee.priceState").value("UNCHECKED"))
                    .andExpect(jsonPath("$.items[?(@.name=='객체')].feeState").value("FAILED"))
                    .andExpect(jsonPath("$.items[?(@.name=='숫자')].feeState").value("READY"))
                    .andExpect(jsonPath("$.items[?(@.name=='숫자')].fee.priceState").value("UNKNOWN"))
                    .andExpect(jsonPath("$.items[?(@.name=='null')].feeState").value("READY"))
                    .andExpect(jsonPath("$.items[?(@.name=='null')].fee.priceState").value("UNKNOWN"));
        }
    }

    /** 읽을 수 없는 곳이 이어져도 제공처 장애로 보지 않고 다음 장소를 부른다. */
    @Test
    void unreadablePlacesDoNotStopTheNextOne() throws Exception {
        for (int i = 0; i < 4; i++) {
            texts.put(externalId(save("고장" + i, "14", null)), RAW + "[]");
        }
        save("정상", "14", "2,000원");

        fees(1, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.feeState=='FAILED')]", hasSize(4)))
                .andExpect(jsonPath("$.items[0].fee.sortAmount").value(2000));
    }

    /** 실패한 곳을 되풀이해 눌러도 하루 몫을 쓰지 않는다. */
    @Test
    void failedPlaceIsNotCalledAgainForAWhile() throws Exception {
        long good = save("정상", "14", "무료");
        long bad = save("고장", "14", null);
        texts.put(externalId(bad), RAW + "[]");
        properties.setFeeRetryInterval(Duration.ofMinutes(10));

        for (int i = 0; i < 3; i++) {
            fee(bad).andExpect(status().isOk()).andExpect(jsonPath("$.feeState").value("FAILED"));
        }
        assertEquals(1, counters.count(prefix + ":FEE", today()));
        // 데이터가 이상한 곳은 다른 장소를 막지 않는다
        fee(good).andExpect(jsonPath("$.feeState").value("READY"));

        texts.put(externalId(bad), "3,000원");
        properties.setFeeRetryInterval(Duration.ZERO);
        fee(bad).andExpect(jsonPath("$.feeState").value("READY")).andExpect(jsonPath("$.fee.sortAmount").value(3000));
    }

    /** 제공처 장애나 키 거부가 이어지면 장소를 바꿔 가며 물어도 더 부르지 않는다. */
    @Test
    void providerFailuresPauseEveryPlace() throws Exception {
        for (int i = 0; i < 9; i++) {
            save("장소" + i, "14", "무료");
        }
        long another = attraction("다른 곳", "14", "무료");
        fee(attraction("먼저", "14", "무료")).andExpect(jsonPath("$.feeState").value("READY"));
        properties.setFeeRetryInterval(Duration.ofMinutes(10));
        SERVER.requests().clear();
        SERVER.handler(request -> new Response(503, ""));

        for (int i = 0; i < 3; i++) {
            fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='FAILED')]", hasSize(9)))
                    .andExpect(jsonPath("$.retryAfterSeconds").isEmpty());
        }
        fee(another).andExpect(jsonPath("$.feeState").value("FAILED"));
        assertEquals(3, SERVER.requests().size());

        properties.setFeeRetryInterval(Duration.ZERO);
        SERVER.handler(request -> new Response(200, TourApiMockServer.gatewayError("22", "LIMITED")));
        fee(another).andExpect(jsonPath("$.feeState").value("LIMITED"));
        properties.setFeeRetryInterval(Duration.ofMinutes(10));
        fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='LIMITED')]", hasSize(9)));
        assertEquals(4, SERVER.requests().size());

        properties.setFeeRetryInterval(Duration.ZERO);
        SERVER.handler(this::answer);
        fee(another).andExpect(jsonPath("$.feeState").value("READY"));
    }

    @Test
    void ownShareEndsWithoutTouchingTheOthers() throws Exception {
        properties.setFeeMaxCallsPerDay(2);
        for (int i = 0; i < 4; i++) {
            save("장소" + i, "14", "무료");
        }
        fees(1, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.retryAfterSeconds").isEmpty())
                .andExpect(jsonPath("$.items[?(@.feeState=='READY')]", hasSize(2)))
                .andExpect(jsonPath("$.items[?(@.feeState=='LIMITED')]", hasSize(2)));
        fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='LIMITED')]", hasSize(2)));
        assertEquals(2, SERVER.requests().size());
        assertEquals(0, counters.count(prefix + ":SYNC", today()));
    }

    @Test
    void oneUserCannotUseTheWholeShare() throws Exception {
        for (int i = 0; i < USER_LIMIT + 1; i++) {
            save("장소" + i, "14", "무료");
        }
        for (int i = 0; i < 4; i++) {
            fees(1, 2).andExpect(status().isOk());
        }
        fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='READY')]", hasSize(USER_LIMIT)))
                .andExpect(jsonPath("$.items[?(@.feeState=='LIMITED')]", hasSize(1)));
        assertEquals(USER_LIMIT, SERVER.requests().size());

        long another = attraction("다른 사용자", "14", "무료");
        mockMvc.perform(get("/api/v1/attractions/" + another + "/fee").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.feeState").value("READY"));
    }

    @Test
    void providerQuotaIsALimitAndKeyProblemStopsAtOnce(CapturedOutput output) throws Exception {
        for (int i = 0; i < 3; i++) {
            save("장소" + i, "14", "무료");
        }
        SERVER.handler(request -> new Response(200, TourApiMockServer.gatewayError("22", "LIMITED")));
        fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='LIMITED')]", hasSize(3)));
        assertEquals(1, SERVER.requests().size());

        SERVER.handler(request -> new Response(200, TourApiMockServer.gatewayError("30", "KEY " + KEY)));
        String body = fees(1, 2).andExpect(jsonPath("$.items[?(@.feeState=='FAILED')]", hasSize(3)))
                .andReturn().getResponse().getContentAsString();
        assertEquals(2, SERVER.requests().size());
        assertEquals(KEY, SERVER.requests().get(1).params().get("serviceKey"));
        for (String secret : List.of(KEY, "it-secret%2Fkey%2B0123%3D%3D")) {
            assertFalse(body.contains(secret));
            assertFalse(output.getAll().contains(secret));
        }
    }

    @Test
    void requestsAreLimitedPerMinute() throws Exception {
        long attraction = attraction("장소", "28", null);
        for (int i = 0; i < 60; i++) {
            fee(attraction).andExpect(status().isOk());
        }
        fee(attraction).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        fees(1, 2).andExpect(status().isTooManyRequests());
    }

    @Test
    void sameTextIsFetchedOnceAndNoConnectionIsHeldMeanwhile() throws Exception {
        long attraction = attraction("장소", "14", "무료");
        AtomicInteger busiest = new AtomicInteger();
        SERVER.handler(request -> {
            sleep(500);
            busiest.accumulateAndGet(dataSource.getHikariPoolMXBean().getActiveConnections(), Math::max);
            return answer(request);
        });
        List<Future<Integer>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) {
                results.add(executor.submit(() -> fee(attraction).andReturn().getResponse().getStatus()));
            }
        }
        for (Future<Integer> result : results) {
            assertEquals(200, result.get());
        }
        assertEquals(1, SERVER.requests().size());
        assertEquals(0, busiest.get());
    }

    @Test
    void nightlyJobFillsOnlyOpenTripsWithinTheShare() throws Exception {
        long saved = save("담은 곳", "14", "무료");
        long outside = save("기간 밖 축제", "15", "무료");
        run(outside, 10, 12);
        long inside = save("기간 안 축제", "15", "무료");
        run(inside, 5, 12);
        long leisure = save("레포츠", "28", "무료");
        long unsaved = attraction("담지 않은 곳", "14", "무료");
        tripId = insertTrip(userId, day(-5), day(-1));
        long past = save("지난 여행", "14", "무료");
        tripId = insertTrip(userId, day(1), day(2));
        long completed = save("완료한 여행", "14", "무료");
        jdbcTemplate.update("UPDATE trips SET completed_at = NOW(3) WHERE id = ?", tripId);

        service.collect();

        assertTrue(checked(saved));
        assertTrue(checked(inside));
        for (long id : new long[] {outside, leisure, unsaved, past, completed}) {
            assertFalse(checked(id));
        }
        SERVER.requests().clear();
        service.collect();
        assertTrue(SERVER.requests().stream().noneMatch(request -> request.params().get("contentId").startsWith(prefix)));
    }

    private Response answer(Request request) {
        String text = texts.get(request.params().get("contentId"));
        if (text == null) {
            return Response.json(TourApiMockServer.okBody(1, 10, 0, null));
        }
        String value = text.startsWith(RAW) ? text.substring(RAW.length()) : "\"" + text + "\"";
        return Response.json(TourApiMockServer.okBody(1, 10, 1, switch (request.params().get("contentTypeId")) {
            case "12" -> "[{\"infoname\": \"입장료\", \"infotext\": " + value + "}]";
            case "14" -> "[{\"usefee\": " + value + "}]";
            default -> "[{\"usetimefestival\": " + value + "}]";
        }));
    }

    private long attraction(String name, String type, String text) {
        String externalId = prefix + UUID.randomUUID().toString().substring(0, 8);
        if (text != null) {
            texts.put(externalId, text);
        }
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name,"
                + " synced_at, created_at, updated_at)"
                + " VALUES (?, ?, (SELECT id FROM regions WHERE code = '1'), ?, NOW(), NOW(), NOW())",
                externalId, type, name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM attractions WHERE external_content_id = ?", Long.class, externalId);
    }

    private String externalId(long attractionId) {
        return jdbcTemplate.queryForObject(
                "SELECT external_content_id FROM attractions WHERE id = ?", String.class, attractionId);
    }

    /** 장소를 만들어 현재 여행에 담는다. */
    private long save(String name, String type, String text) {
        long id = attraction(name, type, text);
        jdbcTemplate.update("UPDATE trip_places SET attraction_id = ? WHERE id = ?", id, insertPlace(tripId, name, null));
        return id;
    }

    private void performance(String name, int from, int to, String price, Duration checkedAgo) {
        String externalId = performancePrefix() + name;
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO performances (external_id, name, start_date, end_date, price_text, price_state,"
                        + " sort_amount, detail_checked_at, last_seen_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                externalId, name, Date.valueOf(day(from)), Date.valueOf(day(to)), price,
                price == null ? null : "PAID", price == null ? null : 5000,
                checkedAgo == null ? null : Timestamp.from(Instant.now().minus(checkedAgo)), now, now, now);
        jdbcTemplate.update("UPDATE trip_places SET performance_id ="
                + " (SELECT id FROM performances WHERE external_id = ?) WHERE id = ?",
                externalId, insertPlace(tripId, name, null));
    }

    private String performancePrefix() {
        return "f" + prefix.substring(6, 12);
    }

    private void run(long attractionId, int from, int to) {
        jdbcTemplate.update("UPDATE attractions SET event_start_date = ?, event_end_date = ? WHERE id = ?",
                Date.valueOf(day(from)), Date.valueOf(day(to)), attractionId);
    }

    private void store(long attractionId, String text, Duration ago) {
        jdbcTemplate.update("INSERT INTO attraction_fees (attraction_id, fee_text, checked_at) VALUES (?, ?, ?)",
                attractionId, text, Timestamp.from(Instant.now().minus(ago)));
    }

    private boolean checked(long attractionId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attraction_fees WHERE attraction_id = ?", Integer.class, attractionId) == 1;
    }

    private Long plannedCost(long attractionId) {
        return jdbcTemplate.queryForObject(
                "SELECT planned_cost FROM trip_places WHERE attraction_id = ?", Long.class, attractionId);
    }

    private String path() {
        return "/api/v1/trips/" + tripId + "/place-fees";
    }

    private ResultActions fees(int from, int to) throws Exception {
        return mockMvc.perform(get(path()).header(HttpHeaders.AUTHORIZATION, bearer)
                .param("from", day(from).toString()).param("to", day(to).toString()));
    }

    private ResultActions fee(long attractionId) throws Exception {
        return mockMvc.perform(
                get("/api/v1/attractions/" + attractionId + "/fee").header(HttpHeaders.AUTHORIZATION, bearer));
    }

    private static LocalDate day(int days) {
        return today().plusDays(days);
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
