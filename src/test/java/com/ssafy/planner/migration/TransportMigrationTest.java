package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.external.HttpTransportApiClient;
import com.ssafy.planner.external.TourApiMockServer;
import com.ssafy.planner.external.TourApiMockServer.Request;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.repository.TransportNodeRepository;
import com.ssafy.planner.service.TransportCaller;
import com.ssafy.planner.service.TransportNodeSyncService;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** V16(결정 D44)을 V15까지 데이터가 있는 임시 스키마에 적용하고, 그 위에서 지점 목록을 맞춘다. */
@SpringBootTest
class TransportMigrationTest {
    @Autowired
    private Environment environment;

    private final String schema = "it_v16_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void createSchema() {
        String url = environment.getRequiredProperty("spring.datasource.url")
                .replaceFirst("^(jdbc:mysql://[^/]+/)[^?]*", "$1" + schema);
        url += (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true";
        dataSource = new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        jdbc = new JdbcTemplate(dataSource);
        migrate("15");
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void addsTablesWithoutTouchingExistingData() {
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES ('u', 'x', 'u', NOW(), NOW())");
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, created_at, updated_at)"
                + " SELECT id, 't', '2027-01-10', '2027-01-12', 1000, NOW(), NOW() FROM users");
        jdbc.update("INSERT INTO trip_common_budgets (trip_id, cost_type, planned_cost, updated_at)"
                + " SELECT id, 'transport', 500, NOW() FROM trips");
        List<String> before = tables();

        migrate("16");

        assertEquals(500, jdbc.queryForObject("SELECT planned_cost FROM trip_common_budgets", Integer.class));
        List<String> added = tables().stream().filter(name -> !before.contains(name)).toList();
        assertEquals(List.of("transport_fare_cache", "transport_nodes"), added);
        assertTrue(tables().containsAll(before));
        // 국내선은 저장하지 않는다(결정 D45)
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "INSERT INTO transport_nodes (mode, external_id, name, synced_at) VALUES ('FLIGHT', 'x', 'x', NOW())"));
    }

    @Test
    void syncsNodesPerModeAndSurvivesFailures() throws Exception {
        migrate("16");
        try (TourApiMockServer server = new TourApiMockServer()) {
            TransportNodeSyncService service = service(server);
            server.handler(request -> switch (request.operation()) {
                case "GetExpBusTrminlList" -> list(request, "terminalId", "terminalNm",
                        "E1:센트럴", "E2:센트럴", "E3:부산", "E4:광주(500)_수수료", "E5:통합단말", "E6:강릉", "E7:전주", "E8:대전");
                case "GetCtyCodeList" -> list(request, "citycode", "cityname", "11:서울특별시", "21:부산광역시");
                case "GetCtyAcctoTrainSttnList" -> request.params().get("cityCode").equals("11")
                        ? list(request, "nodeid", "nodename", "T1:서울", "T2:수서")
                        : list(request, "nodeid", "nodename", "T3:부산");
                default -> new Response(500, "");
            });
            service.syncMissing();
            assertEquals(6, active("EXPRESS_BUS"));
            assertEquals(3, active("TRAIN"));
            assertEquals("서울특별시", jdbc.queryForObject(
                    "SELECT city_name FROM transport_nodes WHERE external_id = 'T2'", String.class));
            // 시외버스는 실패했지만 나머지는 저장됐다. 다시 켜면 빈 수단만 받는다
            assertEquals(0, active("INTERCITY_BUS"));
            server.requests().clear();
            service.syncMissing();
            assertEquals(List.of("GetSuberbsBusTrminlList"),
                    server.requests().stream().map(Request::operation).distinct().toList());

            // 사라진 지점은 끄고, 이름이 바뀌면 고치며 ID는 그대로다
            long id = jdbc.queryForObject("SELECT id FROM transport_nodes WHERE external_id = 'E3'", Long.class);
            server.handler(request -> request.operation().equals("GetExpBusTrminlList")
                    ? list(request, "terminalId", "terminalNm", "E1:센트럴", "E2:센트럴", "E3:부산종합", "E6:강릉", "E7:전주")
                    : new Response(500, ""));
            service.syncAll();
            assertEquals(5, active("EXPRESS_BUS"));
            assertEquals("부산종합", jdbc.queryForObject(
                    "SELECT name FROM transport_nodes WHERE id = ? AND is_active", String.class, id));
            assertEquals(3, active("TRAIN"));

            // 목록이 크게 줄거나 비면 아무것도 끄지 않는다
            server.handler(request -> request.operation().equals("GetExpBusTrminlList")
                    ? list(request, "terminalId", "terminalNm", "E1:센트럴")
                    : Response.json(TourApiMockServer.okBody(1, 500, 0, null)));
            service.syncAll();
            assertEquals(5, active("EXPRESS_BUS"));
            assertEquals(3, active("TRAIN"));
        }
    }

    private TransportNodeSyncService service(TourApiMockServer server) throws Exception {
        TransportProperties properties = new TransportProperties(true, "k", server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(1),
                2, 44, 100, 100, 60, 1000, 6);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        Object counters = create("com.ssafy.planner.repository.DailyCallCounterRepository", jdbc);
        Object caller = create(TransportCaller.class.getName(),
                properties, counters, null, transactions, Clock.systemUTC());
        Object nodes = create(TransportNodeRepository.class.getName(), jdbc);
        return (TransportNodeSyncService) create(TransportNodeSyncService.class.getName(), properties,
                new HttpTransportApiClient(HttpClient.newHttpClient(), properties, JsonMapper.builder().build()),
                caller, nodes, transactions, Clock.systemUTC());
    }

    /** 생성자가 패키지 안에서만 보인다. */
    private static Object create(String type, Object... args) throws Exception {
        var constructor = Class.forName(type).getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    private int active(String mode) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transport_nodes WHERE is_active AND mode = ?",
                Integer.class, TransportMode.valueOf(mode).name());
    }

    private static Response list(Request request, String idField, String nameField, String... rows) {
        List<String> items = java.util.Arrays.stream(rows).map(row -> row.split(":"))
                .map(row -> "{\"%s\": \"%s\", \"%s\": \"%s\"}".formatted(idField, row[0], nameField, row[1])).toList();
        return Response.json(TourApiMockServer.okBody(1, 500, rows.length, "[" + String.join(",", items) + "]"));
    }

    private List<String> tables() {
        return jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = ?"
                + " ORDER BY table_name", String.class, schema);
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target(target).load().migrate();
    }
}
