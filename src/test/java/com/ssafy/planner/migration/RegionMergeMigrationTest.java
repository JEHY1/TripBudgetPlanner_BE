package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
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

/** V10(광주·전남 통합, 결정 D35)을 빈 DB와 V9까지 데이터가 있는 DB에 적용한다. 테스트마다 임시 스키마를 만들고 지운다. */
@SpringBootTest
class RegionMergeMigrationTest {
    @Autowired
    private Environment environment;

    private final String schema = "it_v10_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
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
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void emptyDatabaseGetsOneMergedRegionAndNoBackfill() {
        migrate("10");

        assertMergedRegions();
        assertEquals(0, count("SELECT COUNT(*) FROM attraction_sync_state"));
    }

    @Test
    void existingDataMovesToTheMergedRegionAndBackfillIsRequested() {
        migrate("9");
        long gwangju = regionId("5");
        long jeonnam = regionId("38");
        long sejong = regionId("8");
        long seoul = regionId("1");
        jdbc.update("INSERT INTO regions (parent_id, code, name) VALUES (?, 'CHILD', '광주 하위')", gwangju);
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES ('u', 'x', 'u', NOW(), NOW())");
        long userId = jdbc.queryForObject("SELECT id FROM users", Long.class);
        insertTrip(userId, "광주", gwangju);
        insertTrip(userId, "전남", jeonnam);
        insertTrip(userId, "세종", sejong);
        insertTrip(userId, "서울", seoul);
        insertTrip(userId, "미정", null);
        insertAttraction("G", gwangju);
        insertAttraction("J", jeonnam);
        insertAttraction("S", seoul);
        jdbc.update("INSERT INTO trip_places (trip_id, attraction_id, name, created_at, updated_at)"
                + " SELECT t.id, a.id, '담은 장소', NOW(), NOW() FROM trips t JOIN attractions a ON a.external_content_id = 'G'"
                + " WHERE t.name = '광주'");
        // 하나는 적재를 마쳤고 하나는 진행 중이다. 커서와 완료 시각은 바뀌지 않아야 한다.
        jdbc.update("INSERT INTO attraction_sync_state (source, scope_key, last_modified_cursor, last_success_at, updated_at)"
                + " VALUES ('TOURAPI_KOR2', 'contentType:12', 'INCR:20261219:1:20261219', NOW(3), NOW(3)),"
                + " ('TOURAPI_KOR2', 'contentType:39', 'FULL:20261219:30', NULL, NOW(3))");

        migrate("10");

        assertMergedRegions();
        assertEquals(jeonnam, regionId("38"));
        assertEquals(jeonnam, jdbc.queryForObject("SELECT parent_id FROM regions WHERE code = 'CHILD'", Long.class));
        assertEquals(List.of(jeonnam, jeonnam, sejong, seoul),
                jdbc.queryForList("SELECT region_id FROM trips WHERE region_id IS NOT NULL ORDER BY id", Long.class));
        assertEquals(5, count("SELECT COUNT(*) FROM trips WHERE data_version = 3 AND updated_at = '2026-12-01 00:00:00'"));
        assertEquals(List.of(jeonnam, jeonnam, seoul),
                jdbc.queryForList("SELECT region_id FROM attractions WHERE is_active = TRUE ORDER BY id", Long.class));
        assertEquals(1, count("SELECT COUNT(*) FROM trip_places p JOIN attractions a ON a.id = p.attraction_id"
                + " WHERE p.name = '담은 장소' AND a.external_content_id = 'G'"));
        assertEquals(List.of("INCR:20261219:1:20261219", "FULL:20261219:30"), jdbc.queryForList(
                "SELECT last_modified_cursor FROM attraction_sync_state WHERE scope_key LIKE 'contentType:%' ORDER BY id",
                String.class));
        assertEquals(List.of("regionBackfill:12", "regionBackfill:36110"), jdbc.queryForList(
                "SELECT scope_key FROM attraction_sync_state WHERE source = 'TOURAPI_KOR2'"
                        + " AND last_modified_cursor IS NULL AND last_success_at IS NULL ORDER BY scope_key", String.class));
    }

    /** V12(결정 D41): 적재를 마친 관광타입만 전체를 다시 받고, 진행 중인 적재와 기동 시 적재 조건은 그대로다. */
    @Test
    void finishedScopesAreRescannedForCoordinates() {
        migrate("11");
        jdbc.update("INSERT INTO attraction_sync_state (source, scope_key, last_modified_cursor, last_success_at, updated_at)"
                + " VALUES ('TOURAPI_KOR2', 'contentType:12', 'INCR:20261219:1:20261219', NOW(3), NOW(3)),"
                + " ('TOURAPI_KOR2', 'contentType:39', 'FULL:20261219:30', NULL, NOW(3)),"
                + " ('TOURAPI_KOR2', 'regionBackfill:12', 'FULL:20261219:3', NOW(3), NOW(3))");

        migrate("12");

        assertEquals(java.util.Arrays.asList(null, "FULL:20261219:30", "FULL:20261219:3"), jdbc.queryForList(
                "SELECT last_modified_cursor FROM attraction_sync_state ORDER BY id", String.class));
        assertEquals(2, count("SELECT COUNT(*) FROM attraction_sync_state WHERE last_success_at IS NOT NULL"));
    }

    private void assertMergedRegions() {
        assertEquals(16, count("SELECT COUNT(*) FROM regions WHERE parent_id IS NULL"));
        assertEquals(0, count("SELECT COUNT(*) FROM regions WHERE code = '5' OR name IN ('광주광역시', '전라남도')"));
        assertEquals(Map.of("name", "전남광주통합특별시", "ldong_regn_code", "12"),
                jdbc.queryForMap("SELECT name, ldong_regn_code FROM regions WHERE code = '38'"));
        assertEquals(Map.of("name", "세종특별자치시", "ldong_regn_code", "36110"),
                jdbc.queryForMap("SELECT name, ldong_regn_code FROM regions WHERE code = '8'"));
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target(target).load().migrate();
    }

    private void insertTrip(long userId, String name, Long regionId) {
        jdbc.update("INSERT INTO trips (user_id, region_id, name, start_date, end_date, data_version, created_at, updated_at)"
                + " VALUES (?, ?, ?, '2026-12-01', '2026-12-02', 3, '2026-12-01', '2026-12-01')", userId, regionId, name);
    }

    private void insertAttraction(String contentId, long regionId) {
        jdbc.update("INSERT INTO attractions (external_content_id, external_content_type, region_id, name, synced_at,"
                + " created_at, updated_at) VALUES (?, '12', ?, ?, NOW(), NOW(), NOW())", contentId, regionId, contentId);
    }

    private long regionId(String code) {
        return jdbc.queryForObject("SELECT id FROM regions WHERE code = ?", Long.class, code);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }
}
