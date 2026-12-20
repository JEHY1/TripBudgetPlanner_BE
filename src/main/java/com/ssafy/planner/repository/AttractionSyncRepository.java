package com.ssafy.planner.repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관광정보 동기화용 쓰기 쿼리와 `attraction_sync_state` 범위 행 잠금. */
@Repository
public class AttractionSyncRepository {
    /** local 프로필 선택 시드(`db/local-seed/local_attractions.sql`)의 콘텐츠 ID 접두사. TourAPI 데이터가 아니다. */
    public static final String LOCAL_SEED_ID_PREFIX = "LOCAL-SEED-";

    /** 한 지역만 다시 받는 범위 키의 접두사. 뒤에 법정동 시도 코드가 붙는다(V10). */
    public static final String REGION_BACKFILL_PREFIX = "regionBackfill:";

    private final JdbcTemplate jdbcTemplate;

    AttractionSyncRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 관광지 유형을 code(contentTypeId) 기준으로 넣거나 이름을 갱신한다. 정렬 순서는 처음 넣을 때만 정한다. */
    public void upsertPlaceType(String code, String name, int sortOrder) {
        jdbcTemplate.update(
                "INSERT INTO place_types (code, name, sort_order) VALUES (?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE name = VALUES(name)",
                code, name, sortOrder);
    }

    public Map<String, Long> placeTypeIdsByCode() {
        Map<String, Long> ids = new HashMap<>();
        jdbcTemplate.query("SELECT id, code FROM place_types",
                rs -> { ids.put(rs.getString("code"), rs.getLong("id")); });
        return ids;
    }

    /** 법정동 시도 코드가 연결된 지역의 이름을 갱신한다. 연결된 지역이 없으면 0. */
    public int updateRegionNameByLdongCode(String ldongRegnCode, String name) {
        return jdbcTemplate.update(
                "UPDATE regions SET name = ? WHERE ldong_regn_code = ? AND name <> ?",
                name, ldongRegnCode, name);
    }

    public boolean regionExistsByLdongCode(String ldongRegnCode) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM regions WHERE ldong_regn_code = ?", Integer.class, ldongRegnCode);
        return count != null && count > 0;
    }

    public Map<String, Long> regionIdsByLdongCode() {
        Map<String, Long> ids = new HashMap<>();
        jdbcTemplate.query("SELECT id, ldong_regn_code FROM regions WHERE ldong_regn_code IS NOT NULL",
                rs -> { ids.put(rs.getString("ldong_regn_code"), rs.getLong("id")); });
        return ids;
    }

    /**
     * external content ID 기준 upsert. 소개(description)와 축제 기간은 동기화 목록 응답에 없으므로 갱신하지 않는다.
     * @return 1이면 새 행, 2면 값이 바뀐 갱신, 0이면 변경 없음(MySQL affected rows 규칙)
     */
    public int upsertAttraction(AttractionUpsert row, Instant now) {
        Timestamp timestamp = Timestamp.from(now);
        return jdbcTemplate.update(
                "INSERT INTO attractions (external_content_id, external_content_type, region_id, place_type_id, name,"
                        + " description, address, image_url, longitude, latitude, is_active, synced_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE"
                        + " external_content_type = VALUES(external_content_type),"
                        + " region_id = VALUES(region_id),"
                        + " place_type_id = VALUES(place_type_id),"
                        + " name = VALUES(name),"
                        + " address = VALUES(address),"
                        + " image_url = VALUES(image_url),"
                        + " longitude = COALESCE(VALUES(longitude), longitude),"
                        + " latitude = COALESCE(VALUES(latitude), latitude),"
                        + " is_active = VALUES(is_active),"
                        + " synced_at = VALUES(synced_at),"
                        + " updated_at = VALUES(updated_at)",
                row.externalContentId(), row.externalContentType(), row.regionId(), row.placeTypeId(), row.name(),
                row.address(), row.imageUrl(), row.longitude(), row.latitude(), row.active(), timestamp, timestamp, timestamp);
    }

    /** 축제 기간만 바꾼다. 아직 적재되지 않은 콘텐츠면 0. */
    public int updateEventPeriod(String externalContentId, LocalDate start, LocalDate end, Instant now) {
        return jdbcTemplate.update(
                "UPDATE attractions SET event_start_date = ?, event_end_date = ?, updated_at = ?"
                        + " WHERE external_content_id = ?"
                        + " AND NOT (event_start_date <=> ? AND event_end_date <=> ?)",
                date(start), date(end), Timestamp.from(now), externalContentId, date(start), date(end));
    }

    private static Date date(LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

    public long countActive(String contentTypeId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_type = ? AND is_active = TRUE",
                Long.class, contentTypeId);
        return count == null ? 0 : count;
    }

    public long countActiveNotSyncedSince(String contentTypeId, Instant cutoff) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_type = ? AND is_active = TRUE AND synced_at < ?",
                Long.class, contentTypeId, Timestamp.from(cutoff));
        return count == null ? 0 : count;
    }

    /** cutoff 이후 동기화되지 않은 활성 관광지를 비활성화한다(물리 삭제 없음, `synced_at`은 그대로 둔다). */
    public int deactivateNotSyncedSince(String contentTypeId, Instant cutoff, Instant now) {
        return jdbcTemplate.update(
                "UPDATE attractions SET is_active = FALSE, updated_at = ?"
                        + " WHERE external_content_type = ? AND is_active = TRUE AND synced_at < ?",
                Timestamp.from(now), contentTypeId, Timestamp.from(cutoff));
    }

    /** 범위 상태 행이 없으면 만든다(커서 null = 최초 적재 전). */
    public void ensureState(String source, String scopeKey, Instant now) {
        jdbcTemplate.update(
                "INSERT IGNORE INTO attraction_sync_state (source, scope_key, updated_at) VALUES (?, ?, ?)",
                source, scopeKey, Timestamp.from(now));
    }

    /** 트랜잭션 안에서 범위 상태 행을 잠그고 현재 커서를 읽는다. */
    public Optional<SyncState> lockState(String source, String scopeKey) {
        return jdbcTemplate.query(
                        "SELECT last_modified_cursor, last_success_at FROM attraction_sync_state"
                                + " WHERE source = ? AND scope_key = ? FOR UPDATE",
                        (rs, row) -> new SyncState(
                                rs.getString("last_modified_cursor"),
                                rs.getTimestamp("last_success_at") == null
                                        ? null : rs.getTimestamp("last_success_at").toInstant()),
                        source, scopeKey)
                .stream()
                .findFirst();
    }

    public Optional<SyncState> findState(String source, String scopeKey) {
        return jdbcTemplate.query(
                        "SELECT last_modified_cursor, last_success_at FROM attraction_sync_state"
                                + " WHERE source = ? AND scope_key = ?",
                        (rs, row) -> new SyncState(
                                rs.getString("last_modified_cursor"),
                                rs.getTimestamp("last_success_at") == null
                                        ? null : rs.getTimestamp("last_success_at").toInstant()),
                        source, scopeKey)
                .stream()
                .findFirst();
    }

    /** 커서를 옮긴다. successAt이 null이 아니면 마지막 성공 시각도 남긴다. */
    public void updateState(String source, String scopeKey, String cursor, Instant successAt, long runId, Instant now) {
        jdbcTemplate.update(
                "UPDATE attraction_sync_state SET last_modified_cursor = ?,"
                        + " last_success_at = COALESCE(?, last_success_at), last_job_execution_id = ?, updated_at = ?"
                        + " WHERE source = ? AND scope_key = ?",
                cursor, successAt == null ? null : Timestamp.from(successAt), runId, Timestamp.from(now),
                source, scopeKey);
    }

    /**
     * 주어진 관광타입의 관광지 수(활성·비활성 모두). local 시드 행은 TourAPI 데이터가 아니라서 세지 않는다.
     * 기동 시 최초 적재(결정 D23)가 "관광지 테이블이 비어 있는지"를 판단할 때 쓴다.
     */
    public long countSyncedAttractions(List<String> contentTypeIds) {
        if (contentTypeIds.isEmpty()) {
            return 0;
        }
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions WHERE external_content_type IN (" + placeholders(contentTypeIds.size())
                        + ") AND external_content_id NOT LIKE ?",
                Long.class, args(contentTypeIds, LOCAL_SEED_ID_PREFIX + "%"));
        return count == null ? 0 : count;
    }

    /** 최초 적재를 시작했지만(상태 행 있음) 한 번도 끝내지 못한(`last_success_at` 없음) 범위 키. */
    public List<String> scopesNeverCompleted(String source, List<String> scopeKeys) {
        if (scopeKeys.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.queryForList(
                "SELECT scope_key FROM attraction_sync_state WHERE source = ? AND last_success_at IS NULL"
                        + " AND scope_key IN (" + placeholders(scopeKeys.size()) + ") ORDER BY scope_key",
                String.class, args(List.of(source), scopeKeys));
    }

    /** migration이 다시 받으라고 표시했지만 아직 끝나지 않은 지역의 범위 키(결정 D35). */
    public List<String> pendingRegionBackfills(String source) {
        return jdbcTemplate.queryForList(
                "SELECT scope_key FROM attraction_sync_state WHERE source = ? AND last_success_at IS NULL"
                        + " AND scope_key LIKE ? ORDER BY scope_key",
                String.class, source, REGION_BACKFILL_PREFIX + "%");
    }

    /** 주어진 관광타입의 활성 관광지 수를 지역 이름별로 센다(진행 로그용). */
    public Map<String, Long> countActiveByRegion(List<String> contentTypeIds) {
        if (contentTypeIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbcTemplate.query(
                "SELECT r.name AS region_name, COUNT(*) AS cnt FROM attractions a JOIN regions r ON r.id = a.region_id"
                        + " WHERE a.is_active = TRUE AND a.external_content_type IN (" + placeholders(contentTypeIds.size())
                        + ") GROUP BY r.id, r.name ORDER BY r.id",
                rs -> { counts.put(rs.getString("region_name"), rs.getLong("cnt")); },
                contentTypeIds.toArray());
        return Collections.unmodifiableMap(counts);
    }

    private static String placeholders(int size) {
        return String.join(", ", Collections.nCopies(size, "?"));
    }

    private static Object[] args(List<String> first, Object... rest) {
        Object[] values = new Object[first.size() + rest.length];
        for (int i = 0; i < first.size(); i++) {
            values[i] = first.get(i);
        }
        System.arraycopy(rest, 0, values, first.size(), rest.length);
        return values;
    }

    private static Object[] args(List<String> first, List<String> second) {
        return args(first, second.toArray());
    }

    public record SyncState(String cursor, Instant lastSuccessAt) {
    }

    public record AttractionUpsert(
            String externalContentId,
            String externalContentType,
            long regionId,
            Long placeTypeId,
            String name,
            String address,
            String imageUrl,
            BigDecimal longitude,
            BigDecimal latitude,
            boolean active) {
    }
}
