package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.HttpPerformanceApiClient;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Request;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.TripRepository;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V17을 V16까지 데이터가 있는 임시 스키마에 적용하고, 그 위에서 공연을 수집한다(결정 D46). 제공처는 목 서버다. */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class PerformanceSyncServiceTest {
    private static final String KEY = "it-secret/key+0123==";
    private static final Instant NOW = Instant.parse("2026-12-22T00:00:00Z");
    private static final int PAGE_SIZE = 3;

    @Autowired
    private Environment environment;

    private final String schema = "it_v17_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private TourApiMockServer server;
    /** 제공처 목록에 지금 있는 행. */
    private List<String> listed;
    private int maxDetailCalls = 100;
    private String key = KEY;

    @BeforeEach
    void setUp() throws Exception {
        String url = environment.getRequiredProperty("spring.datasource.url")
                .replaceFirst("^(jdbc:mysql://[^/]+/)[^?]*", "$1" + schema);
        url += (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true";
        dataSource = new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        jdbc = new JdbcTemplate(dataSource);
        migrate("16");
        server = new TourApiMockServer();
        server.handler(this::answer);
    }

    @AfterEach
    void tearDown() {
        server.close();
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void migrationKeepsSavedPlacesAndAllowsOnlyOneSource() {
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES ('u', 'x', 'u', NOW(), NOW())");
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, created_at, updated_at)"
                + " SELECT id, 't', '2027-01-10', '2027-01-12', 1000, NOW(), NOW() FROM users");
        jdbc.update("INSERT INTO attractions (external_content_id, region_id, name, synced_at, created_at, updated_at)"
                + " SELECT 'a1', MIN(id), 'a', NOW(), NOW(), NOW() FROM regions");
        jdbc.update("INSERT INTO trip_places (trip_id, attraction_id, name, planned_cost, created_at, updated_at)"
                + " SELECT t.id, a.id, 'a', 700, NOW(), NOW() FROM trips t, attractions a");

        migrate("17");

        assertEquals(700, jdbc.queryForObject(
                "SELECT planned_cost FROM trip_places WHERE performance_id IS NULL", Integer.class));
        jdbc.update("INSERT INTO performances (external_id, name, start_date, end_date, last_seen_at, created_at,"
                + " updated_at) VALUES ('p1', 'p', '2027-01-10', '2027-01-10', NOW(), NOW(), NOW())");
        String add = "INSERT INTO trip_places (trip_id, performance_id, name, created_at, updated_at)"
                + " SELECT t.id, p.id, 'p', NOW(), NOW() FROM trips t, performances p";
        jdbc.update(add);
        assertThrows(DataAccessException.class, () -> jdbc.update(add));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE trip_places p, attractions a"
                + " SET p.attraction_id = a.id WHERE p.performance_id IS NOT NULL"));
        // 담긴 공연은 지울 수 없다
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM performances"));
    }

    @Test
    void collectsEveryPageAndMapsRegions(CapturedOutput output) throws Exception {
        migrate("17");
        listed = List.of(
                row("1", "&amp;lt;이성산성&amp;gt;", "20261220", "20261222", "음악/콘서트", "서울"),
                row("2", "목포 공연", "20261225", "20261225", "연극", "광주"),
                row("3", "미술 전시", "20261225", "20261225", "전시", "서울"),
                row("4", "전주 공연", "20261225", "20261226", "국악", "전북특별자치도"),
                row("5", "군산 공연", "20261225", "20261226", "국악", "전북"),
                row("6", "거꾸로 공연", "20261226", "20261225", "연극", "서울"),
                row("7", "모르는 곳", "20270101", "20270301", "무용/발레", "해외"),
                row("8", "축제", "20270101", "20270301", "행사/축제", "부산"));

        service(NOW).sync();

        assertEquals(List.of("1", "2", "4", "5", "7"),
                jdbc.queryForList("SELECT external_id FROM performances ORDER BY external_id", String.class));
        assertEquals("〈이성산성〉", value("name", "1"));
        // 제공처는 전남 공연도 모두 광주로 준다
        assertEquals("38", regionCode("2"));
        assertEquals(regionCode("4"), regionCode("5"));
        assertNull(value("region_id", "7"));
        assertEquals("PAID", value("price_state", "1"));
        assertEquals("10000", value("sort_amount", "1"));
        assertEquals("https://example.com/1", value("link_url", "1"));
        assertEquals(3, calls("period2").size());
        assertEquals("20261222", calls("period2").getFirst().params().get("from"));
        assertEquals("20270324", calls("period2").getFirst().params().get("to"));
        assertEquals("2027-03-24", jdbc.queryForObject(
                "SELECT collected_through FROM performance_sync_state", String.class));
        assertTrue(output.getAll().contains("invalid=1 unknownRegion=1"));
        assertFalse(output.getAll().contains("it-secret"));
    }

    @Test
    void resumesDetailsWhereItStopped() throws Exception {
        migrate("17");
        listed = plays(5);
        maxDetailCalls = 2;
        service(NOW).sync();
        assertEquals(2, count("detail_checked_at IS NOT NULL"));
        assertEquals(3, count("price_state IS NULL"));

        // 같은 날에는 한도가 남지 않아 더 부르지 않는다
        server.requests().clear();
        service(NOW.plus(Duration.ofHours(4))).resume();
        assertTrue(server.requests().isEmpty());

        // 다음 날에는 받지 않은 것부터 받는다
        service(NOW.plus(Duration.ofHours(23))).resume();
        assertEquals(List.of("3", "4"), calls("detail2").stream().map(r -> r.params().get("seq")).toList());
        assertTrue(calls("period2").isEmpty());
        service(NOW.plus(Duration.ofHours(47))).resume();
        assertEquals(5, count("price_state = 'PAID'"));
        assertEquals(2, calls("period2").size());
    }

    @Test
    void anUnfinishedListIsRepeatedAndMarksNothing() throws Exception {
        migrate("17");
        listed = plays(5);
        service(NOW).sync();
        listed = plays(4);

        // 두 번째 쪽에서 실패하면 사라진 공연을 표시하지 않고, 다음 실행이 목록을 처음부터 받는다
        Instant next = NOW.plus(Duration.ofHours(25));
        server.handler(request -> request.operation().equals("period2") && request.params().get("PageNo").equals("2")
                ? new Response(500, "") : answer(request));
        service(next).sync();
        assertEquals(0, count("missing_since IS NOT NULL"));
        server.requests().clear();
        server.handler(this::answer);
        service(next.plus(Duration.ofHours(4))).resume();
        assertEquals(2, calls("period2").size());
        assertEquals("5", jdbc.queryForObject(
                "SELECT external_id FROM performances WHERE missing_since IS NOT NULL", String.class));

        // 다시 나타나면 표시를 지우고 ID는 그대로다
        String id = value("id", "5");
        listed = plays(5);
        service(next.plus(Duration.ofDays(2))).sync();
        assertEquals(0, count("missing_since IS NOT NULL"));
        assertEquals(id, value("id", "5"));
    }

    @Test
    void doesNotTrustAnEmptyShortenedOrCollapsedList() throws Exception {
        migrate("17");
        listed = plays(5);
        service(NOW).sync();
        String completed = jdbc.queryForObject("SELECT list_completed_at FROM performance_sync_state", String.class);

        // 전체 수를 채우지 못한 목록과 빈 목록은 끝까지 받은 것이 아니다
        server.handler(request -> request.operation().equals("period2")
                ? list(request.params().get("PageNo").equals("1") ? plays(3) : List.of(), 9) : answer(request));
        service(NOW.plus(Duration.ofDays(1))).sync();
        server.handler(request -> request.operation().equals("period2") ? list(List.of(), 0) : answer(request));
        service(NOW.plus(Duration.ofDays(2))).sync();
        assertEquals(0, count("missing_since IS NOT NULL"));
        assertEquals(completed, jdbc.queryForObject(
                "SELECT list_completed_at FROM performance_sync_state", String.class));

        // 끝까지 받았어도 한꺼번에 많이 사라지면 표시하지 않는다
        server.handler(this::answer);
        listed = plays(2);
        service(NOW.plus(Duration.ofDays(3))).sync();
        assertEquals(0, count("missing_since IS NOT NULL"));
    }

    @Test
    void keepsKnownFeesWhenDetailsFailOrDisappear() throws Exception {
        migrate("17");
        listed = plays(8);
        service(NOW).sync();

        // 일주일이 지나면 다시 확인한다. 빈 상세는 이미 받은 요금을 지우지 않는다
        Instant later = NOW.plus(Duration.ofDays(8));
        server.requests().clear();
        server.handler(request -> request.operation().equals("detail2") ? xml("<items/>") : answer(request));
        service(later).sync();
        assertEquals(8, calls("detail2").size());
        assertEquals(8, count("price_state = 'PAID' AND sort_amount = 10000"));

        // 이어서 다섯 번 실패하면 멈춘다
        server.requests().clear();
        server.handler(request -> request.operation().equals("detail2") ? new Response(500, "") : answer(request));
        service(later.plus(Duration.ofDays(8))).sync();
        assertEquals(5, calls("detail2").size());
        assertEquals(8, count("price_state = 'PAID'"));

        // 키가 거부되면 바로 멈춘다
        server.requests().clear();
        server.handler(request -> new Response(403, TourApiMockServer.gatewayError("30", "ERROR")));
        service(later.plus(Duration.ofDays(9))).sync();
        assertEquals(1, server.requests().size());
    }

    @Test
    void retriesOnceWhenCalledTooFast() throws Exception {
        migrate("17");
        listed = plays(1);
        server.handler(request -> server.requests().size() == 1
                ? new Response(200, TourApiMockServer.gatewayError("23", "TOO FAST")) : answer(request));

        service(NOW).sync();

        assertEquals(2, calls("period2").size());
        assertEquals(1, count("price_state = 'PAID'"));
    }

    @Test
    void recalculatesStoredTextAndDeletesOnlyUnusedOldPerformances() throws Exception {
        migrate("17");
        listed = plays(3);
        service(NOW).sync();
        jdbc.update("UPDATE performances SET price_state = 'UNKNOWN', sort_amount = NULL WHERE external_id = '1'");
        jdbc.update("UPDATE performances SET start_date = '2026-01-01', end_date = '2026-01-02'"
                + " WHERE external_id IN ('2', '3')");
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES ('u', 'x', 'u', NOW(), NOW())");
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, created_at, updated_at)"
                + " SELECT id, 't', '2026-01-01', '2026-01-02', 1000, NOW(), NOW() FROM users");
        jdbc.update("INSERT INTO trip_places (trip_id, performance_id, name, removed_at, created_at, updated_at)"
                + " SELECT t.id, p.id, 'p', NOW(), NOW(), NOW() FROM trips t, performances p WHERE p.external_id = '3'");
        listed = plays(1);

        service(NOW.plus(Duration.ofHours(1))).sync();

        assertEquals("10000", value("sort_amount", "1"));
        assertEquals(List.of("1", "3"),
                jdbc.queryForList("SELECT external_id FROM performances ORDER BY external_id", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trip_places", Integer.class));
    }

    @Test
    void doesNothingWithoutAKey(CapturedOutput output) throws Exception {
        migrate("17");
        key = "";

        service(NOW).sync();

        assertTrue(server.requests().isEmpty());
        assertTrue(output.getAll().contains("CULTURE_SERVICE_KEY"));
    }

    private PerformanceSyncService service(Instant now) throws Exception {
        Clock clock = Clock.fixed(now, ZoneId.of("Asia/Seoul"));
        PerformanceProperties properties = new PerformanceProperties(true, key, server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ZERO, Duration.ofMillis(1),
                93, PAGE_SIZE, 100, maxDetailCalls, 100);
        HttpPerformanceApiClient client = new HttpPerformanceApiClient(HttpClient.newHttpClient(), properties);
        PerformanceRepository repository = create(PerformanceRepository.class, jdbc);
        PerformanceCaller caller =
                new PerformanceCaller(properties, create(DailyCallCounterRepository.class, jdbc), clock);
        return new PerformanceSyncService(properties, client, caller,
                new PerformanceDetailFetcher(client, caller, repository, clock), repository,
                create(TripRepository.class, jdbc), new DataSourceTransactionManager(dataSource), clock);
    }

    private static <T> T create(Class<T> type, JdbcTemplate jdbc) throws Exception {
        var constructor = type.getDeclaredConstructor(JdbcTemplate.class);
        constructor.setAccessible(true);
        return constructor.newInstance(jdbc);
    }

    private void migrate(String version) {
        Flyway.configure().dataSource(dataSource).target(version).load().migrate();
    }

    private Response answer(Request request) {
        if (request.operation().equals("detail2")) {
            String seq = request.params().get("seq");
            return xml("<items><item><seq>%s</seq><price>전석 10,000원</price><url>https://example.com/%s</url></item></items>"
                    .formatted(seq, seq));
        }
        int page = Integer.parseInt(request.params().get("PageNo"));
        int from = Math.min((page - 1) * PAGE_SIZE, listed.size());
        return list(listed.subList(from, Math.min(from + PAGE_SIZE, listed.size())), listed.size());
    }

    private static Response list(List<String> rows, int total) {
        return xml("<totalCount>" + total + "</totalCount><items>" + String.join("", rows) + "</items>");
    }

    private static Response xml(String body) {
        return new Response(200, "<response><header><resultCode>00</resultCode></header><body>" + body
                + "</body></response>");
    }

    /** 2027년 1월 내내 하는 공연. */
    private static List<String> plays(int count) {
        return new ArrayList<>(IntStream.rangeClosed(1, count)
                .mapToObj(i -> row(Integer.toString(i), "공연" + i, "20270101", "20270131", "연극", "서울")).toList());
    }

    private static String row(String seq, String title, String start, String end, String realm, String area) {
        return ("<item><seq>%s</seq><title>%s</title><startDate>%s</startDate><endDate>%s</endDate><place>극장</place>"
                + "<realmName>%s</realmName><area>%s</area><sigungu>어디</sigungu></item>")
                .formatted(seq, title, start, end, realm, area);
    }

    private List<Request> calls(String operation) {
        return server.requests().stream().filter(request -> request.operation().equals(operation)).toList();
    }

    private int count(String where) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM performances WHERE " + where, Integer.class);
    }

    private String value(String column, String externalId) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM performances WHERE external_id = ?", String.class, externalId);
    }

    private String regionCode(String externalId) {
        return jdbc.queryForObject("SELECT r.code FROM performances p JOIN regions r ON r.id = p.region_id"
                + " WHERE p.external_id = ?", String.class, externalId);
    }
}
