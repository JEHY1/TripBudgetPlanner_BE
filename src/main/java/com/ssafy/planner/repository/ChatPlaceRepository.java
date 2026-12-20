package com.ssafy.planner.repository;

import com.ssafy.planner.model.ChatPlaceRecord;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 챗봇 도구가 읽는 장소. 모든 조회는 활성 장소만 돌려준다. */
@Repository
public class ChatPlaceRepository {
    private static final String SELECT = """
            SELECT a.id, a.name, a.external_content_type, a.place_type_id, t.name AS type_name,
                   a.region_id, r.code AS region_code, r.name AS region_name, a.address, a.image_url,
                   a.event_start_date, a.event_end_date, a.latitude, a.longitude
            FROM attractions a
            JOIN regions r ON r.id = a.region_id
            LEFT JOIN place_types t ON t.id = a.place_type_id
            WHERE a.is_active = TRUE
            """;
    private static final RowMapper<ChatPlaceRecord> MAPPER = (rs, row) -> new ChatPlaceRecord(
            rs.getLong("id"),
            rs.getString("name"),
            rs.getString("external_content_type"),
            rs.getObject("place_type_id", Long.class),
            rs.getString("type_name"),
            rs.getLong("region_id"),
            rs.getString("region_code"),
            rs.getString("region_name"),
            rs.getString("address"),
            rs.getString("image_url"),
            localDate(rs.getDate("event_start_date")),
            localDate(rs.getDate("event_end_date")),
            number(rs.getBigDecimal("latitude")),
            number(rs.getBigDecimal("longitude")));

    private final JdbcTemplate jdbcTemplate;

    ChatPlaceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record Point(double latitude, double longitude) {
    }

    /** 값이 null이거나 빈 조건은 쓰지 않는다. near가 있으면 반경 안을 가까운 순으로, 없으면 seed로 섞은 순으로 준다. */
    public record PlaceFilter(
            Long regionId,
            String district,
            String keyword,
            Collection<String> contentTypes,
            Point near,
            int radiusMeters,
            Collection<Long> excludedIds,
            long seed,
            int limit) {
    }

    /** 축제를 뺀 장소 검색. */
    public List<ChatPlaceRecord> searchPlaces(PlaceFilter filter) {
        StringBuilder sql = new StringBuilder(SELECT)
                .append(" AND (a.external_content_type IS NULL OR a.external_content_type <> '15')");
        List<Object> arguments = new ArrayList<>();
        appendArea(sql, arguments, filter.regionId(), filter.district(), filter.keyword());
        if (!filter.contentTypes().isEmpty()) {
            sql.append(" AND a.external_content_type IN (").append(marks(filter.contentTypes().size())).append(')');
            arguments.addAll(filter.contentTypes());
        }
        if (!filter.excludedIds().isEmpty()) {
            sql.append(" AND a.id NOT IN (").append(marks(filter.excludedIds().size())).append(')');
            arguments.addAll(filter.excludedIds());
        }
        if (filter.near() != null) {
            double latitude = filter.near().latitude();
            double longitude = filter.near().longitude();
            double latitudeRange = filter.radiusMeters() / 111_000.0;
            double longitudeRange = latitudeRange / Math.cos(Math.toRadians(latitude));
            String distance = "ST_Distance_Sphere(POINT(a.longitude, a.latitude), POINT(?, ?))";
            sql.append(" AND a.latitude BETWEEN ? AND ? AND a.longitude BETWEEN ? AND ? AND ")
                    .append(distance).append(" <= ? ORDER BY ").append(distance).append(", a.id LIMIT ?");
            arguments.addAll(List.of(latitude - latitudeRange, latitude + latitudeRange,
                    longitude - longitudeRange, longitude + longitudeRange,
                    longitude, latitude, filter.radiusMeters(), longitude, latitude, filter.limit()));
        } else {
            // 사진이 있는 곳을 먼저, 같은 질문이라도 늘 같은 곳만 나오지 않게 섞는다.
            sql.append(" ORDER BY (a.image_url IS NULL), RAND(?) LIMIT ?");
            arguments.add(filter.seed());
            arguments.add(filter.limit());
        }
        return jdbcTemplate.query(sql.toString(), MAPPER, arguments.toArray());
    }

    /** [from, to]와 하루라도 겹치는 축제. to가 null이면 from 이후에 끝나는 모든 축제. */
    public List<ChatPlaceRecord> searchFestivals(
            Long regionId, String district, String keyword, LocalDate from, LocalDate to, int limit) {
        StringBuilder sql = new StringBuilder(SELECT)
                .append(" AND a.external_content_type = '15' AND a.event_start_date IS NOT NULL")
                .append(" AND a.event_end_date >= ?");
        List<Object> arguments = new ArrayList<>(List.of(Date.valueOf(from)));
        if (to != null) {
            sql.append(" AND a.event_start_date <= ?");
            arguments.add(Date.valueOf(to));
        }
        appendArea(sql, arguments, regionId, district, keyword);
        sql.append(" ORDER BY a.event_start_date, a.id LIMIT ?");
        arguments.add(limit);
        return jdbcTemplate.query(sql.toString(), MAPPER, arguments.toArray());
    }

    /** 기간을 모르는 축제. 지난 축제일 수 있으므로 부르는 쪽이 확인이 필요하다고 표시한다. */
    public List<ChatPlaceRecord> searchFestivalsWithUnknownPeriod(
            Long regionId, String district, String keyword, LocalDate today, int limit) {
        StringBuilder sql = new StringBuilder(SELECT)
                .append(" AND a.external_content_type = '15'")
                .append(" AND (a.event_start_date IS NULL OR a.event_end_date IS NULL)")
                .append(" AND (a.event_end_date IS NULL OR a.event_end_date >= ?)");
        List<Object> arguments = new ArrayList<>(List.of(Date.valueOf(today)));
        appendArea(sql, arguments, regionId, district, keyword);
        sql.append(" ORDER BY a.id DESC LIMIT ?");
        arguments.add(limit);
        return jdbcTemplate.query(sql.toString(), MAPPER, arguments.toArray());
    }

    public List<ChatPlaceRecord> findActive(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(SELECT + " AND a.id IN (" + marks(ids.size()) + ")", MAPPER, ids.toArray());
    }

    /** 그 지역(시도와 시군구) 장소들의 가운데 좌표와 대표 주소. 시군구 이름을 날씨 격자로 바꾸는 데 쓴다. */
    public Optional<AreaCenter> findCenter(Long regionId, String district) {
        StringBuilder sql = new StringBuilder("""
                SELECT a.region_id, r.code, AVG(a.latitude) AS latitude, AVG(a.longitude) AS longitude,
                       MIN(a.address) AS address
                FROM attractions a JOIN regions r ON r.id = a.region_id
                WHERE a.is_active = TRUE AND a.latitude IS NOT NULL AND a.longitude IS NOT NULL
                """);
        List<Object> arguments = new ArrayList<>();
        if (regionId != null) {
            sql.append(" AND a.region_id = ?");
            arguments.add(regionId);
        }
        sql.append(" AND a.address LIKE ? ESCAPE '!' GROUP BY a.region_id, r.code ORDER BY COUNT(*) DESC LIMIT 1");
        arguments.add(contains(district));
        return jdbcTemplate.query(sql.toString(), (rs, row) -> new AreaCenter(
                rs.getString("code"), rs.getDouble("latitude"), rs.getDouble("longitude"),
                rs.getString("address")), arguments.toArray()).stream().findFirst();
    }

    public record AreaCenter(String regionCode, double latitude, double longitude, String address) {
    }

    private static void appendArea(
            StringBuilder sql, List<Object> arguments, Long regionId, String district, String keyword) {
        if (regionId != null) {
            sql.append(" AND a.region_id = ?");
            arguments.add(regionId);
        }
        if (district != null) {
            for (String word : district.strip().split("\\s+")) {
                sql.append(" AND a.address LIKE ? ESCAPE '!'");
                arguments.add(contains(word));
            }
        }
        if (keyword != null) {
            sql.append(" AND (a.name LIKE ? ESCAPE '!' OR a.address LIKE ? ESCAPE '!')");
            arguments.add(contains(keyword));
            arguments.add(contains(keyword));
        }
    }

    private static String contains(String value) {
        return "%" + AttractionRepository.escapeLike(value.strip()) + "%";
    }

    private static String marks(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static LocalDate localDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static Double number(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }
}
