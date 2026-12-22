package com.ssafy.planner.repository;

import com.ssafy.planner.external.TransportApiClient.Node;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.model.TransportNodeRecord;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 터미널과 역. 이름이 같은 고속버스 터미널 코드들은 한 곳으로 묶어 읽는다. */
@Repository
public class TransportNodeRepository {
    private static final RowMapper<TransportNodeRecord> MAPPER = (rs, row) -> new TransportNodeRecord(
            rs.getLong("id"),
            TransportMode.valueOf(rs.getString("mode")),
            rs.getString("external_id"),
            rs.getString("name"),
            rs.getString("city_name"));

    private final JdbcTemplate jdbcTemplate;

    TransportNodeRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 묶은 곳마다 ID가 가장 작은 행을 준다. 이름이 정확히 같은 것, 그 이름으로 시작하는 것 순서다. */
    public List<TransportNodeRecord> search(TransportMode mode, String keyword, int limit) {
        String escaped = keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return jdbcTemplate.query(
                """
                SELECT n.id, n.mode, n.external_id, n.name, n.city_name
                FROM transport_nodes n
                JOIN (SELECT MIN(id) AS id FROM transport_nodes
                      WHERE mode = ? AND is_active = TRUE
                        AND (name LIKE ? ESCAPE '!' OR city_name LIKE ? ESCAPE '!')
                      GROUP BY name, city_name, IF(mode = 'EXPRESS_BUS', 0, id)) g ON g.id = n.id
                ORDER BY n.name = ? DESC, n.name LIKE ? ESCAPE '!' DESC, CHAR_LENGTH(n.name), n.name, n.id
                LIMIT ?
                """,
                MAPPER, mode.name(), "%" + escaped + "%", "%" + escaped + "%", keyword, escaped + "%", limit);
    }

    public Optional<TransportNodeRecord> find(long id) {
        return jdbcTemplate.query(
                        "SELECT id, mode, external_id, name, city_name FROM transport_nodes WHERE id = ?", MAPPER, id)
                .stream().findFirst();
    }

    /**
     * 함께 조회할 지금 쓰는 코드. 고속버스는 이름이 같은 코드를 모두 준다. 시외버스는 같은 도에 이름만 같은
     * 다른 지역의 정류소가 있어 묶지 않는다.
     */
    public List<TransportNodeRecord> findCodes(TransportNodeRecord node) {
        if (node.mode() != TransportMode.EXPRESS_BUS) {
            return jdbcTemplate.query(
                    """
                    SELECT id, mode, external_id, name, city_name FROM transport_nodes
                    WHERE id = ? AND is_active = TRUE
                    """,
                    MAPPER, node.id());
        }
        return jdbcTemplate.query(
                """
                SELECT id, mode, external_id, name, city_name FROM transport_nodes
                WHERE mode = ? AND is_active = TRUE AND name = ? AND city_name <=> ?
                ORDER BY id
                """,
                MAPPER, node.mode().name(), node.name(), node.cityName());
    }

    public int countActive(TransportMode mode) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transport_nodes WHERE mode = ? AND is_active = TRUE", Integer.class, mode.name());
        return count == null ? 0 : count;
    }

    public void upsert(TransportMode mode, List<Node> nodes, Instant syncedAt) {
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO transport_nodes (mode, external_id, name, city_name, is_active, synced_at)
                VALUES (?, ?, ?, ?, TRUE, ?)
                ON DUPLICATE KEY UPDATE name = VALUES(name), city_name = VALUES(city_name),
                    is_active = TRUE, synced_at = VALUES(synced_at)
                """,
                nodes, 500, (statement, node) -> {
                    statement.setString(1, mode.name());
                    statement.setString(2, node.externalId());
                    statement.setString(3, node.name());
                    statement.setString(4, node.cityName());
                    statement.setTimestamp(5, Timestamp.from(syncedAt));
                });
    }

    /** 이번 목록에 없던 지점을 끈다. 저장한 운임이 참조하므로 지우지 않는다. */
    public int deactivateNotSyncedSince(TransportMode mode, Instant syncedAt) {
        return jdbcTemplate.update(
                "UPDATE transport_nodes SET is_active = FALSE WHERE mode = ? AND is_active = TRUE AND synced_at < ?",
                mode.name(), Timestamp.from(syncedAt));
    }
}
