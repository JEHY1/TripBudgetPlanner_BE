package com.ssafy.planner.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관광정보 동기화용 쓰기 쿼리와 `attraction_sync_state` 범위 행 잠금. */
@Repository
public class AttractionSyncRepository {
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
     * external content ID 기준 upsert. 소개(description)는 동기화 목록 응답에 없으므로 갱신하지 않는다.
     * @return 1이면 새 행, 2면 값이 바뀐 갱신, 0이면 변경 없음(MySQL affected rows 규칙)
     */
    public int upsertAttraction(AttractionUpsert row, Instant now) {
        Timestamp timestamp = Timestamp.from(now);
        return jdbcTemplate.update(
                "INSERT INTO attractions (external_content_id, external_content_type, region_id, place_type_id, name,"
                        + " description, address, image_url, is_active, synced_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE"
                        + " external_content_type = VALUES(external_content_type),"
                        + " region_id = VALUES(region_id),"
                        + " place_type_id = VALUES(place_type_id),"
                        + " name = VALUES(name),"
                        + " address = VALUES(address),"
                        + " image_url = VALUES(image_url),"
                        + " is_active = VALUES(is_active),"
                        + " synced_at = VALUES(synced_at),"
                        + " updated_at = VALUES(updated_at)",
                row.externalContentId(), row.externalContentType(), row.regionId(), row.placeTypeId(), row.name(),
                row.address(), row.imageUrl(), row.active(), timestamp, timestamp, timestamp);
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
            boolean active) {
    }
}
