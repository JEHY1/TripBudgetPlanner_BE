package com.ssafy.planner.repository;

import com.ssafy.planner.model.AttractionRecord;
import com.ssafy.planner.model.AttractionTypeRecord;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AttractionRepository {
    private static final String COLUMNS =
            "id, external_content_id, name, description, region_id, place_type_id, address, image_url";

    private static final RowMapper<AttractionRecord> ATTRACTION_MAPPER = (rs, row) -> {
        long typeId = rs.getLong("place_type_id");
        Long nullableTypeId = rs.wasNull() ? null : typeId;
        return new AttractionRecord(
                rs.getLong("id"),
                rs.getString("external_content_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getLong("region_id"),
                nullableTypeId,
                rs.getString("address"),
                rs.getString("image_url"));
    };

    private static final RowMapper<AttractionTypeRecord> TYPE_MAPPER = (rs, row) -> new AttractionTypeRecord(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"));

    private final JdbcTemplate jdbcTemplate;

    AttractionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<AttractionRecord> searchActive(Long regionId, Long typeId, String keyword, int page, int size) {
        List<Object> arguments = new ArrayList<>();
        String where = whereClause(regionId, typeId, keyword, arguments);
        arguments.add(size);
        arguments.add((long) page * size);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM attractions" + where + " ORDER BY name ASC, id ASC LIMIT ? OFFSET ?",
                ATTRACTION_MAPPER,
                arguments.toArray());
    }

    public long countActive(Long regionId, Long typeId, String keyword) {
        List<Object> arguments = new ArrayList<>();
        String where = whereClause(regionId, typeId, keyword, arguments);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM attractions" + where,
                Long.class,
                arguments.toArray());
        return count == null ? 0 : count;
    }

    public Optional<AttractionRecord> findActive(long attractionId) {
        return jdbcTemplate.query(
                        "SELECT " + COLUMNS + " FROM attractions WHERE id = ? AND is_active = TRUE",
                        ATTRACTION_MAPPER,
                        attractionId)
                .stream()
                .findFirst();
    }

    public Optional<DescriptionState> findDescriptionState(long attractionId) {
        return jdbcTemplate.query(
                        "SELECT external_content_id, description, description_checked_at FROM attractions"
                                + " WHERE id = ? AND is_active = TRUE",
                        (rs, row) -> new DescriptionState(
                                rs.getString("external_content_id"),
                                rs.getString("description"),
                                rs.getTimestamp("description_checked_at") == null
                                        ? null : rs.getTimestamp("description_checked_at").toInstant()),
                        attractionId)
                .stream()
                .findFirst();
    }

    /** 원본에 소개가 없으면 description은 null이고 확인한 시각만 남는다. */
    public void saveDescription(long attractionId, String description, Instant checkedAt) {
        jdbcTemplate.update(
                "UPDATE attractions SET description = ?, description_checked_at = ? WHERE id = ?",
                description, Timestamp.from(checkedAt), attractionId);
    }

    public record DescriptionState(String externalContentId, String description, Instant checkedAt) {
    }

    public List<AttractionTypeRecord> listTypes() {
        return jdbcTemplate.query(
                "SELECT id, code, name FROM place_types ORDER BY sort_order, id",
                TYPE_MAPPER);
    }

    private static String whereClause(Long regionId, Long typeId, String keyword, List<Object> arguments) {
        StringBuilder where = new StringBuilder(" WHERE is_active = TRUE");
        if (regionId != null) {
            where.append(" AND region_id = ?");
            arguments.add(regionId);
        }
        if (typeId != null) {
            where.append(" AND place_type_id = ?");
            arguments.add(typeId);
        }
        if (keyword != null) {
            where.append(" AND LOWER(name) LIKE ? ESCAPE '!'");
            arguments.add("%" + escapeLike(keyword.toLowerCase(java.util.Locale.ROOT)) + "%");
        }
        return where.toString();
    }

    static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
