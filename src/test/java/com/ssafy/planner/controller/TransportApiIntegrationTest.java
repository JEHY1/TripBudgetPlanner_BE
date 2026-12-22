package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Request;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 터미널 검색과 기준 운임 조회(결정 D44, D45). TAGO는 목 서버다. */
@ExtendWith(OutputCaptureExtension.class)
class TransportApiIntegrationTest extends ApiIntegrationTestSupport {
    private static final String KEY = "it-secret/key+0123==";
    private static final String ENCODED_KEY = "it-secret%2Fkey%2B0123%3D%3D";
    private static final int DAILY_LIMIT = 40;
    private static final int USER_LIMIT = 20;
    private static final TourApiMockServer SERVER = startServer();

    @Autowired
    private HikariDataSource dataSource;

    private String prefix;

    @DynamicPropertySource
    static void transportProperties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.transport.enabled", () -> "true");
        registry.add("ssafy.transport.service-key", () -> KEY);
        registry.add("ssafy.transport.base-url", SERVER::baseUrl);
        registry.add("ssafy.transport.call-timeout", () -> "PT0.7S");
        registry.add("ssafy.transport.rate-limit-backoff", () -> "PT0.01S");
        registry.add("ssafy.transport.max-calls-per-second", () -> "200");
        registry.add("ssafy.transport.max-calls-per-day", () -> DAILY_LIMIT);
        registry.add("ssafy.transport.max-calls-per-user-per-day", () -> USER_LIMIT);
    }

    @BeforeEach
    void setUp() throws Exception {
        // 기동할 때 목록을 채우는 스레드가 목 서버를 부르는 동안에는 시작하지 않는다
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("transport-node-load")) {
                thread.join(10_000);
            }
        }
        SERVER.reset();
        prefix = "it" + UUID.randomUUID().toString().substring(0, 8);
        resetCounters();
    }

    @AfterEach
    void deleteTransportRows() {
        jdbcTemplate.update("DELETE FROM transport_fare_cache WHERE origin_node_id IN "
                + "(SELECT id FROM transport_nodes WHERE external_id LIKE ?)", prefix + "%");
        jdbcTemplate.update("DELETE FROM transport_nodes WHERE external_id LIKE ?", prefix + "%");
        resetCounters();
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Test
    void groupsFaresByGradeAndSortsByFare(CapturedOutput output) throws Exception {
        LocalDate date = today().plusDays(5);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        SERVER.handler(request -> trips(
                train("KTX-산천(A-type)", date, "0900", "1140", "54400"),
                train("KTX", date, "0700", "0940", "54400"),
                train("KTX", date, "0800", "1040", "48000"),
                train("무궁화호", date, "2350", null, "28600"),
                train("누리로", date, "0600", "1100", "0"),
                train("누리로", date, "0610", "1100", ""),
                train("무궁화호", date.plusDays(1), "0500", "1000", "10000")));

        fares(from, to, date)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("TRAIN"))
                .andExpect(jsonPath("$.origin.name").value(prefix + "서울"))
                .andExpect(jsonPath("$.state").value("FARES"))
                .andExpect(jsonPath("$.requestedDate").value(date.toString()))
                .andExpect(jsonPath("$.basisDate").value(date.toString()))
                .andExpect(jsonPath("$.freshness").value("FRESH"))
                .andExpect(jsonPath("$.incomplete").value(false))
                .andExpect(jsonPath("$.options", hasSize(4)))
                .andExpect(jsonPath("$.options[0].gradeName").value("무궁화호"))
                .andExpect(jsonPath("$.options[0].adultFare").value(28600))
                .andExpect(jsonPath("$.options[0].departures[0].departAt").value(date + "T23:50:00+09:00"))
                .andExpect(jsonPath("$.options[0].departures[0].arriveAt").isEmpty())
                .andExpect(jsonPath("$.options[1].gradeName").value("KTX"))
                .andExpect(jsonPath("$.options[1].adultFare").value(48000))
                .andExpect(jsonPath("$.options[2].adultFare").value(54400))
                .andExpect(jsonPath("$.options[2].departures", hasSize(2)))
                .andExpect(jsonPath("$.options[2].departures[0].departAt").value(date + "T07:00:00+09:00"))
                .andExpect(jsonPath("$.options[3].gradeName").value("누리로"))
                .andExpect(jsonPath("$.options[3].adultFare").isEmpty())
                .andExpect(jsonPath("$.options[3].departures", hasSize(2)));

        assertEquals(1, fareCalls().size());
        assertTrue(fareCalls().getFirst().rawQuery().contains("serviceKey=" + ENCODED_KEY));
        assertEquals(date.format(DateTimeFormatter.BASIC_ISO_DATE), fareCalls().getFirst().params().get("depPlandTime"));
        // 저장된 값은 다시 부르지 않는다
        fares(from, to, date).andExpect(status().isOk()).andExpect(jsonPath("$.options", hasSize(4)));
        assertEquals(1, fareCalls().size());
        assertNoKey(output);
    }

    @Test
    void mergesEveryCodeOfTheSameExpressTerminal() throws Exception {
        LocalDate date = today().plusDays(1);
        long first = node("EXPRESS_BUS", "센트럴", "A1");
        long second = node("EXPRESS_BUS", "센트럴", "A2");
        long to = node("EXPRESS_BUS", "광주", "B1");
        node("EXPRESS_BUS", "센트럴옆", "A3");
        SERVER.handler(request -> request.params().get("depTerminalId").endsWith("A2")
                ? trips(bus("우등", date, "0900", 33500), bus("고속", date, "1000", 22700))
                : trips());

        fares(first, to, date)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FARES"))
                .andExpect(jsonPath("$.incomplete").value(false))
                .andExpect(jsonPath("$.options[0].adultFare").value(22700))
                .andExpect(jsonPath("$.options", hasSize(2)));
        assertEquals(2, fareCalls().size());

        mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                        .param("mode", "EXPRESS_BUS").param("keyword", prefix + "센트럴"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(Long.toString(first)))
                .andExpect(jsonPath("$[0].name").value(prefix + "센트럴"));
        // 묶인 다른 코드의 ID도 같은 곳이다
        fares(second, first, date).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("SAME_AS_ORIGIN"));
    }

    /** 시외버스는 같은 도에 이름만 같은 다른 지역의 정류소가 있다. */
    @Test
    void doesNotMergeIntercityStopsThatOnlyShareAName() throws Exception {
        LocalDate date = today().plusDays(1);
        long first = node("INTERCITY_BUS", "죽산", "A1");
        node("INTERCITY_BUS", "죽산", "A2");
        long to = node("INTERCITY_BUS", "춘천");
        SERVER.handler(request -> trips(bus("일반", date, "0900", 7700)));

        fares(first, to, date).andExpect(status().isOk()).andExpect(jsonPath("$.options", hasSize(1)));
        assertEquals(1, fareCalls().size());
        mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                        .param("mode", "INTERCITY_BUS").param("keyword", prefix + "죽산"))
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void marksTheResultWhenOneOfTheCodesFails() throws Exception {
        LocalDate date = today().plusDays(1);
        long from = node("EXPRESS_BUS", "센트럴", "A1");
        node("EXPRESS_BUS", "센트럴", "A2");
        long to = node("EXPRESS_BUS", "광주");
        SERVER.handler(request -> request.params().get("depTerminalId").endsWith("A2")
                ? new Response(500, "") : trips(bus("우등", date, "0900", 33500)));

        fares(from, to, date).andExpect(status().isOk())
                .andExpect(jsonPath("$.incomplete").value(true))
                .andExpect(jsonPath("$.options", hasSize(1)));

        // 확인한 코드에 편이 없고 나머지는 실패했으면 "편이 없다"고 답하지 않는다
        LocalDate other = today().plusDays(2);
        SERVER.handler(request -> request.params().get("depTerminalId").endsWith("A2")
                ? new Response(500, "") : trips());
        fares(from, to, other).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_ERROR"));
    }

    @Test
    void returnsTodaysFaresAsAReferenceBeyondTheSearchableRange() throws Exception {
        long from = node("EXPRESS_BUS", "서울");
        long to = node("EXPRESS_BUS", "부산");
        SERVER.handler(request -> trips(bus("우등", today(), "0000", 43300)));

        // 2일 뒤까지는 그 날짜를 조회한다(목 서버는 오늘 편만 주므로 결과가 없다)
        fares(from, to, today().plusDays(2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("NO_RESULT"))
                .andExpect(jsonPath("$.basisDate").value(today().plusDays(2).toString()));
        fares(from, to, today().plusDays(3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REFERENCE"))
                .andExpect(jsonPath("$.requestedDate").value(today().plusDays(3).toString()))
                .andExpect(jsonPath("$.basisDate").value(today().toString()))
                .andExpect(jsonPath("$.options[0].adultFare").value(43300))
                .andExpect(jsonPath("$.options[0].departures", hasSize(0)));
        assertEquals(today().format(DateTimeFormatter.BASIC_ISO_DATE), fareCalls().getLast().params().get("depPlandTime"));
        // 오늘을 직접 고르면 이미 떠난 편은 뺀다
        fares(from, to, today()).andExpect(jsonPath("$.state").value("NO_RESULT"));

        long trainFrom = node("TRAIN", "서울역");
        long trainTo = node("TRAIN", "부산역");
        fares(trainFrom, trainTo, today().plusDays(44));
        assertEquals(today().plusDays(44).format(DateTimeFormatter.BASIC_ISO_DATE),
                fareCalls().getLast().params().get("depPlandTime"));
        fares(trainFrom, trainTo, today().plusDays(45));
        assertEquals(today().format(DateTimeFormatter.BASIC_ISO_DATE), fareCalls().getLast().params().get("depPlandTime"));
    }

    @Test
    void showsSavedFaresOfTheSameDateWhenTheProviderFails() throws Exception {
        LocalDate date = today().plusDays(10);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        Instant fetchedAt = Instant.now().minus(Duration.ofDays(3));
        saved(from, to, date, fetchedAt, date, 48000);
        saved(from, to, date.plusDays(1), Instant.now().minus(Duration.ofDays(15)), date.plusDays(1), 48000);
        SERVER.handler(request -> new Response(503, ""));

        fares(from, to, date).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FARES"))
                .andExpect(jsonPath("$.freshness").value("SAVED"))
                .andExpect(jsonPath("$.fetchedAt", containsString(fetchedAt.toString().substring(0, 19))))
                .andExpect(jsonPath("$.options[0].adultFare").value(48000));
        // 14일이 지난 값과 다른 날짜의 값으로 채우지 않는다
        fares(from, to, date.plusDays(1)).andExpect(status().isBadGateway());
        fares(from, to, date.plusDays(2)).andExpect(status().isBadGateway());
    }

    @Test
    void fallsBackToTheLatestSavedDayForAReference() throws Exception {
        long from = node("EXPRESS_BUS", "서울");
        long to = node("EXPRESS_BUS", "부산");
        saved(from, to, today().minusDays(4), Instant.now().minus(Duration.ofDays(4)), today().minusDays(4), 43000);
        saved(from, to, today().minusDays(2), Instant.now().minus(Duration.ofDays(2)), today().minusDays(2), 43300);
        SERVER.handler(request -> new Response(500, ""));

        fares(from, to, today().plusDays(30)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REFERENCE"))
                .andExpect(jsonPath("$.basisDate").value(today().minusDays(2).toString()))
                .andExpect(jsonPath("$.freshness").value("SAVED"))
                .andExpect(jsonPath("$.options[0].adultFare").value(43300));
    }

    @Test
    void retriesOnceOnlyWhenThePerSecondLimitIsExceeded(CapturedOutput output) throws Exception {
        LocalDate date = today().plusDays(1);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        AtomicInteger calls = new AtomicInteger();
        SERVER.handler(request -> calls.incrementAndGet() == 1
                ? Response.json(TourApiMockServer.gatewayError("23", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_PER_SECOND"))
                : trips(train("KTX", date, "2359", null, "54400")));
        fares(from, to, date).andExpect(status().isOk()).andExpect(jsonPath("$.options", hasSize(1)));
        assertEquals(2, calls.get());
        assertEquals(2, callCount("TRAIN"));

        SERVER.reset();
        SERVER.handler(request -> Response.json(TourApiMockServer.gatewayError("23", "x")));
        fares(from, to, date.plusDays(1)).andExpect(status().isBadGateway());
        assertEquals(2, fareCalls().size());

        // 제공처의 하루 한도(22)와 키 오류(30)는 다시 부르지 않는다
        SERVER.reset();
        SERVER.handler(request -> Response.json(TourApiMockServer.gatewayError("22", "x")));
        fares(from, to, date.plusDays(1)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_LIMIT_EXCEEDED"))
                .andExpect(header().exists("Retry-After"));
        SERVER.handler(request -> new Response(401, TourApiMockServer.gatewayError("30", KEY)));
        fares(from, to, date.plusDays(1)).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_ERROR"));
        assertEquals(2, fareCalls().size());
        assertNoKey(output);
    }

    @Test
    void failsFastOnTimeoutAndKeepsOtherModesWorking(CapturedOutput output) throws Exception {
        LocalDate date = today().plusDays(1);
        long busFrom = node("EXPRESS_BUS", "서울");
        long busTo = node("EXPRESS_BUS", "부산");
        long trainFrom = node("TRAIN", "서울역");
        long trainTo = node("TRAIN", "부산역");
        SERVER.handler(request -> {
            if (request.operation().contains("Expbus")) {
                sleep(1000);
            }
            return trips(train("KTX", date, "2359", null, "54400"));
        });

        fares(busFrom, busTo, date).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_ERROR"))
                .andExpect(jsonPath("$.detail", not(containsString("127.0.0.1"))));
        sleep(500);
        fares(trainFrom, trainTo, date).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("FARES"));
        assertEquals(1, callCount("EXPRESS_BUS"));
        assertNoKey(output);
    }

    @Test
    void stopsCallingWhenADailyLimitIsReached() throws Exception {
        LocalDate date = today().plusDays(1);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        SERVER.handler(request -> trips(train("KTX", date, "2359", null, "54400")));
        jdbcTemplate.update("INSERT INTO daily_call_counters (usage_date, counter_key, call_count) VALUES (?, ?, ?)",
                Date.valueOf(today()), "TAGO:TRAIN", DAILY_LIMIT);

        fares(from, to, date).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_LIMIT_EXCEEDED"))
                .andExpect(header().exists("Retry-After"));
        assertEquals(0, fareCalls().size());
        assertEquals(DAILY_LIMIT, callCount("TRAIN"));
        // 한도를 다 써도 저장된 값은 보여 준다
        saved(from, to, date, Instant.now().minus(Duration.ofDays(2)), date, 50000);
        fares(from, to, date).andExpect(status().isOk()).andExpect(jsonPath("$.freshness").value("SAVED"));
    }

    @Test
    void limitsExternalCallsPerUser() throws Exception {
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        SERVER.handler(request -> trips());
        for (int i = 0; i < USER_LIMIT; i++) {
            fares(from, to, today().plusDays(10 + i)).andExpect(status().isOk());
        }
        fares(from, to, today().plusDays(40)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PRICE_SOURCE_LIMIT_EXCEEDED"));
        assertEquals(USER_LIMIT, fareCalls().size());
        // 다른 사용자는 계속 조회한다
        mockMvc.perform(fareRequest(from, to, today().plusDays(40), otherBearer)).andExpect(status().isOk());
    }

    @Test
    void limitsRequestsPerMinute() throws Exception {
        for (int i = 0; i < 60; i++) {
            mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                    .param("mode", "TRAIN").param("keyword", prefix)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                        .param("mode", "TRAIN").param("keyword", prefix))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void sharesOneExternalCallBetweenConcurrentRequestsWithoutHoldingAConnection() throws Exception {
        LocalDate date = today().plusDays(1);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        List<Integer> activeConnections = new ArrayList<>();
        SERVER.handler(request -> {
            sleep(400);
            activeConnections.add(dataSource.getHikariPoolMXBean().getActiveConnections());
            return trips(train("KTX", date, "2359", null, "54400"));
        });
        Callable<Integer> request = () -> mockMvc.perform(fareRequest(from, to, date, bearer))
                .andReturn().getResponse().getStatus();
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(executor.submit(request));
            }
            for (Future<Integer> future : futures) {
                assertEquals(200, future.get());
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, fareCalls().size());
        assertEquals(List.of(0), activeConnections);
    }

    @Test
    void readsEveryPageAndASingleItemObject() throws Exception {
        LocalDate date = today().plusDays(1);
        long from = node("TRAIN", "서울");
        long to = node("TRAIN", "부산");
        SERVER.handler(request -> {
            int page = Integer.parseInt(request.params().get("pageNo"));
            return Response.json(TourApiMockServer.okBody(page, 500, 501,
                    train("KTX", date, page == 1 ? "0900" : "1000", null, "54400")));
        });
        fares(from, to, date).andExpect(status().isOk())
                .andExpect(jsonPath("$.options[0].departures", hasSize(2)));
        assertEquals(2, fareCalls().size());

        // 둘째 쪽이 실패하면 앞쪽만으로 답하거나 저장하지 않는다
        SERVER.handler(request -> request.params().get("pageNo").equals("1")
                ? Response.json(TourApiMockServer.okBody(1, 500, 501, train("KTX", date, "0900", null, "1")))
                : new Response(500, ""));
        fares(from, to, date.plusDays(1)).andExpect(status().isBadGateway());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transport_fare_cache WHERE origin_node_id = ?", Integer.class, from));
    }

    @Test
    void rejectsInvalidInput() throws Exception {
        long train = node("TRAIN", "서울");
        long train2 = node("TRAIN", "부산");
        long bus = node("EXPRESS_BUS", "부산");
        long closed = node("TRAIN", "폐역");
        jdbcTemplate.update("UPDATE transport_nodes SET is_active = FALSE WHERE id = ?", closed);
        fares(train, train2, today().minusDays(1)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("date"));
        fares(train, train2, today().plusDays(366)).andExpect(status().isBadRequest());
        fares(train, train, today()).andExpect(jsonPath("$.errors[0].code").value("SAME_AS_ORIGIN"));
        fares(train, bus, today()).andExpect(jsonPath("$.errors[0].code").value("MODE_MISMATCH"));
        fares(train, closed, today()).andExpect(status().isNotFound());
        fares(train, Long.MAX_VALUE, today()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        for (String[] params : new String[][] {
                {"x", "1", "2027-01-01", "INVALID_ID"}, {"1", "2", "2027-02-30", "VALIDATION_ERROR"}}) {
            mockMvc.perform(get("/api/v1/transport-fares").header("Authorization", bearer).param("originId", params[0])
                            .param("destinationId", params[1]).param("date", params[2]))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(params[3]));
        }
        mockMvc.perform(get("/api/v1/transport-fares").header("Authorization", bearer).param("originId", "1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        for (String[] params : new String[][] {{"TRAIN", " "}, {"TRAIN", "가".repeat(51)}, {"SHIP", "부산"}}) {
            mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                            .param("mode", params[0]).param("keyword", params[1]))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        // LIKE 문자는 글자 그대로 찾는다
        mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                        .param("mode", "TRAIN").param("keyword", prefix + "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        for (String path : List.of("/api/v1/transport-fares", "/api/v1/transport-nodes", "/api/v1/price-sources")) {
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        assertEquals(0, fareCalls().size());
    }

    @Test
    void listsFlightsAsLinksOnlyAndNeverLooksThemUp() throws Exception {
        mockMvc.perform(get("/api/v1/price-sources").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transport", hasSize(4)))
                .andExpect(jsonPath("$.transport[0].mode").value("EXPRESS_BUS"))
                .andExpect(jsonPath("$.transport[0].status").value("AVAILABLE"))
                .andExpect(jsonPath("$.transport[0].searchableDays").value(2))
                .andExpect(jsonPath("$.transport[2].searchableDays").value(44))
                .andExpect(jsonPath("$.transport[2].bookingLinks[0].url").value("https://www.korail.com"))
                .andExpect(jsonPath("$.transport[3].mode").value("FLIGHT"))
                .andExpect(jsonPath("$.transport[3].status").value("LINK_ONLY"))
                .andExpect(jsonPath("$.transport[3].searchableDays").isEmpty())
                .andExpect(jsonPath("$.transport[3].bookingLinks[*].url", hasItem("https://www.koreanair.com")));
        mockMvc.perform(get("/api/v1/transport-nodes").header("Authorization", bearer)
                        .param("mode", "FLIGHT").param("keyword", "김포"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TRANSPORT_MODE_NOT_SUPPORTED"));
        assertTrue(SERVER.requests().isEmpty());
    }

    private ResultActions fares(long from, long to, LocalDate date) throws Exception {
        return mockMvc.perform(fareRequest(from, to, date, bearer));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder fareRequest(
            long from, long to, LocalDate date, String authorization) {
        return get("/api/v1/transport-fares").header("Authorization", authorization)
                .param("originId", Long.toString(from))
                .param("destinationId", Long.toString(to))
                .param("date", date.toString());
    }

    private long node(String mode, String name) {
        return node(mode, name, name);
    }

    private long node(String mode, String name, String code) {
        jdbcTemplate.update(
                "INSERT INTO transport_nodes (mode, external_id, name, city_name, synced_at) VALUES (?, ?, ?, NULL, ?)",
                mode, prefix + code, prefix + name, Timestamp.from(Instant.now()));
        return jdbcTemplate.queryForObject("SELECT id FROM transport_nodes WHERE mode = ? AND external_id = ?",
                Long.class, mode, prefix + code);
    }

    private void saved(long from, long to, LocalDate date, Instant fetchedAt, LocalDate departOn, long fare) {
        jdbcTemplate.update(
                """
                INSERT INTO transport_fare_cache
                    (origin_node_id, destination_node_id, service_date, state, trips, fetched_at)
                VALUES (?, ?, ?, 'FARES', ?, ?)
                """,
                from, to, Date.valueOf(date),
                "[{\"grade\":\"일반\",\"fare\":" + fare + ",\"departAt\":\"" + departOn + "T09:00:00\",\"arriveAt\":null}]",
                Timestamp.from(fetchedAt));
    }

    private int callCount(String mode) {
        return jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(call_count), 0) FROM daily_call_counters WHERE counter_key = ?",
                Integer.class, "TAGO:" + mode);
    }

    private void resetCounters() {
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE counter_key LIKE 'TAGO:%'");
    }

    private static List<Request> fareCalls() {
        return SERVER.requests().stream().filter(request -> request.operation().startsWith("GetStrtpnt")).toList();
    }

    private static void assertNoKey(CapturedOutput output) {
        assertFalse(output.getAll().contains(KEY));
        assertFalse(output.getAll().contains(ENCODED_KEY));
        assertFalse(output.getAll().contains("serviceKey="));
    }

    private static Response trips(String... items) {
        return Response.json(TourApiMockServer.okBody(1, 500, items.length,
                items.length == 0 ? null : "[" + String.join(",", items) + "]"));
    }

    private static String train(String grade, LocalDate date, String depart, String arrive, String fare) {
        String day = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        return """
                {"traingradename": "%s", "depplandtime": "%s%s00", "arrplandtime": "%s", "adultcharge": "%s"}
                """.formatted(grade, day, depart, arrive == null ? "" : day + arrive + "00", fare);
    }

    /** 버스 응답의 시각과 운임은 문자열이 아니라 숫자다. */
    private static String bus(String grade, LocalDate date, String depart, long fare) {
        String day = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        return """
                {"gradeNm": "%s", "depPlandTime": %s%s, "arrPlandTime": %s2359, "charge": %d}
                """.formatted(grade, day, depart, day, fare);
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
