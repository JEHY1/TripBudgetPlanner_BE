package com.ssafy.planner.repository;

import com.ssafy.planner.model.TransportFareRecord;
import com.ssafy.planner.model.TransportTrip;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** 지점 코드 한 쌍의 하루 운행을 저장하고 읽는다. */
@Repository
public class TransportFareCacheRepository {
    private static final TypeReference<List<TransportTrip>> TRIPS = new TypeReference<>() {
    };

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    TransportFareCacheRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** 그 날짜의 저장 값. {@code since}보다 먼저 받은 값은 없는 것으로 본다. */
    public Optional<TransportFareRecord> find(long originId, long destinationId, LocalDate date, Instant since) {
        return jdbcTemplate.query(
                        """
                        SELECT service_date, trips, fetched_at FROM transport_fare_cache
                        WHERE origin_node_id = ? AND destination_node_id = ? AND service_date = ? AND fetched_at >= ?
                        """,
                        (rs, row) -> new TransportFareRecord(
                                originId,
                                destinationId,
                                rs.getDate("service_date").toLocalDate(),
                                objectMapper.readValue(rs.getString("trips"), TRIPS),
                                rs.getTimestamp("fetched_at").toInstant()),
                        originId, destinationId, Date.valueOf(date), Timestamp.from(since))
                .stream().findFirst();
    }

    /** 운임이 저장된 가장 최근 운행일({@code until}까지). */
    public Optional<LocalDate> latestFareDate(long originId, long destinationId, LocalDate until, Instant since) {
        return Optional.ofNullable(jdbcTemplate.queryForObject(
                        """
                        SELECT MAX(service_date) FROM transport_fare_cache
                        WHERE origin_node_id = ? AND destination_node_id = ? AND service_date <= ?
                          AND fetched_at >= ? AND state = 'FARES'
                        """,
                        Date.class, originId, destinationId, Date.valueOf(until), Timestamp.from(since)))
                .map(Date::toLocalDate);
    }

    public void save(TransportFareRecord record) {
        jdbcTemplate.update(
                """
                INSERT INTO transport_fare_cache
                    (origin_node_id, destination_node_id, service_date, state, trips, fetched_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE state = VALUES(state), trips = VALUES(trips), fetched_at = VALUES(fetched_at)
                """,
                record.originNodeId(),
                record.destinationNodeId(),
                Date.valueOf(record.serviceDate()),
                record.trips().isEmpty() ? "NO_RESULT" : "FARES",
                objectMapper.writeValueAsString(record.trips()),
                Timestamp.from(record.fetchedAt()));
    }

    public int deleteFetchedBefore(Instant time) {
        return jdbcTemplate.update("DELETE FROM transport_fare_cache WHERE fetched_at < ?", Timestamp.from(time));
    }
}
