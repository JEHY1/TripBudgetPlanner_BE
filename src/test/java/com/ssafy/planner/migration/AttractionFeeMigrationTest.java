package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V18(결정 D47)을 V17까지 데이터가 있는 임시 스키마에 적용한다. */
@SpringBootTest
class AttractionFeeMigrationTest {
    @Autowired
    private Environment environment;

    private final String schema = "it_v18_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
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
        migrate("17");
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void addsOneTableAndKeepsEverythingElse() {
        jdbc.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name, synced_at,"
                + " created_at, updated_at) SELECT 'v18', '14', MIN(id), '미술관', NOW(), NOW(), NOW() FROM regions");
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES ('u', 'x', 'u', NOW(), NOW())");
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, created_at, updated_at)"
                + " SELECT id, 't', '2027-01-10', '2027-01-12', 1000, NOW(), NOW() FROM users");
        jdbc.update("INSERT INTO trip_places (trip_id, attraction_id, name, planned_cost, created_at, updated_at)"
                + " SELECT t.id, a.id, a.name, 700, NOW(), NOW() FROM trips t, attractions a");
        List<String> before = columns();

        migrate("18");

        assertEquals(before, columns().stream().filter(name -> !name.startsWith("attraction_fees.")).toList());
        assertEquals(List.of("attraction_fees.attraction_id", "attraction_fees.checked_at", "attraction_fees.fee_text"),
                columns().stream().filter(name -> name.startsWith("attraction_fees.")).toList());
        assertEquals(700, jdbc.queryForObject("SELECT planned_cost FROM trip_places", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM attraction_fees", Integer.class));

        // 안내가 남아 있어도 이전 코드가 장소를 지우는 데 걸리지 않는다
        jdbc.update("INSERT INTO attraction_fees SELECT id, NULL, NOW(3) FROM attractions");
        jdbc.update("DELETE FROM trip_places");
        jdbc.update("DELETE FROM attractions");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM attraction_fees", Integer.class));
    }

    private List<String> columns() {
        return jdbc.queryForList("SELECT CONCAT(table_name, '.', column_name) FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name <> 'flyway_schema_history'"
                + " ORDER BY table_name, column_name", String.class, schema);
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).target(target).load().migrate();
    }
}
