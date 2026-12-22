package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.PerformanceRepository.Listed;
import com.ssafy.planner.service.TripLifecycleService;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 서로 다른 여행에 동시에 담을 때의 교착. 새 여행들은 `trip_places` 색인의 같은 끝 구간에 들어가므로,
 * 없는 행을 `FOR UPDATE`로 찾으면 서로의 INSERT를 막는다.
 */
@TestPropertySource(properties = "ssafy.performance.enabled=true")
class PlaceAddConcurrencyIntegrationTest extends ApiIntegrationTestSupport {
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PerformanceRepository performances;

    @Autowired
    private TripLifecycleService lifecycleService;

    private final String prefix = "it" + UUID.randomUUID().toString().substring(0, 8);
    private long mine;
    private long others;

    @BeforeEach
    void createTrips() {
        mine = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        others = insertTrip(otherUserId, today().plusDays(1), today().plusDays(3));
    }

    @AfterEach
    void deletePlaces() {
        jdbcTemplate.update("DELETE FROM trip_places WHERE trip_id IN (SELECT id FROM trips WHERE user_id IN (?, ?))",
                userId, otherUserId);
        jdbcTemplate.update("DELETE FROM performances WHERE external_id LIKE ?", prefix + "%");
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
    }

    @Test
    void differentAttractionsInDifferentTrips() throws Exception {
        assertAddedTogether("attractions", "attractionId", attraction("a"), attraction("b"));
    }

    @Test
    void sameAttractionInDifferentTrips() throws Exception {
        long id = attraction("a");
        assertAddedTogether("attractions", "attractionId", id, id);
    }

    @Test
    void differentPerformancesInDifferentTrips() throws Exception {
        assertAddedTogether("performances", "performanceId", performance("a", 1), performance("b", 1));
    }

    @Test
    void samePerformanceInDifferentTrips() throws Exception {
        long id = performance("a", 1);
        assertAddedTogether("performances", "performanceId", id, id);
    }

    /** 오늘 시작했고 최초 계획이 아직 고정되지 않은 여행은 담기 전에 같은 트랜잭션에서 고정한다. */
    @Test
    void tripsThatAreFrozenWhileAdding() throws Exception {
        jdbcTemplate.update("UPDATE trips SET start_date = ? WHERE id IN (?, ?)", Date.valueOf(today()), mine, others);
        assertAddedTogether("attractions", "attractionId", attraction("a"), attraction("b"));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trips WHERE id IN (?, ?) AND initial_plan_frozen_at IS NOT NULL",
                Integer.class, mine, others));
    }

    /** 자정 작업은 여러 여행을 한 트랜잭션에서 고정한다. 앞 여행의 빈 구간을 잠근 채 담는 중인 여행을 기다리면 교착한다. */
    @Test
    void nightlyFreezeWhileAdding() throws Exception {
        jdbcTemplate.update("UPDATE trips SET start_date = ? WHERE id IN (?, ?)", Date.valueOf(today()), mine, others);
        long attraction = attraction("a");
        assertFinishTogether("attractions", attraction,
                () -> add(otherBearer, others, body("attractionId", attraction)), () -> {
                    lifecycleService.freezeStartedPlans();
                    return 0;
                }, List.of(201, 0));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trips WHERE id IN (?, ?) AND initial_plan_frozen_at IS NOT NULL",
                Integer.class, mine, others));
    }

    /** 공연을 담으려고 잡은 행을 정리 작업이 기다리는 동안에도 담을 수 있다. */
    @Test
    void performanceCleanupWhileAdding() throws Exception {
        performance("old", -100);
        long show = performance("new", 1);
        assertFinishTogether("performances", show, () -> add(bearer, mine, body("performanceId", show)),
                () -> performances.deleteUnusedEndedBefore(today().minusDays(90)), List.of(201, 1));
    }

    @Test
    void sameTripKeepsOnePlace() throws Exception {
        long attraction = attraction("a");
        long performance = performance("a", 1);
        for (String body : List.of(body("attractionId", attraction), body("performanceId", performance))) {
            List<Integer> statuses = together(IntStream.range(0, 4)
                    .<Callable<Integer>>mapToObj(i -> () -> add(bearer, mine, body)).toList());
            assertEquals(List.of(200, 200, 200, 201), statuses.stream().sorted().toList());
        }
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_places WHERE trip_id = ?", Integer.class, mine));
    }

    /** 담기, 빼기, 되살리기, 순서 변경이 여러 여행에서 겹치고 그동안 공연 목록 저장과 정리가 돈다. */
    @Test
    void everyPlaceWriteWithPerformanceCollection() throws Exception {
        long[] attractions = {attraction("a"), attraction("b"), attraction("c")};
        long[] shows = {performance("a", 1), performance("b", 1), performance("c", 1)};
        for (int round = 0; round < 8; round++) {
            List<Callable<Integer>> work = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                boolean first = i % 2 == 0;
                long trip = insertTrip(first ? userId : otherUserId, today().plusDays(1), today().plusDays(3));
                String token = first ? bearer : otherBearer;
                String body = i < 3 ? body("attractionId", attractions[i]) : body("performanceId", shows[i - 3]);
                work.add(() -> writeEverything(token, trip, body));
            }
            for (int i = 0; i < 5; i++) {
                performance("old" + round + "-" + i, -100);
            }
            AtomicBoolean done = new AtomicBoolean();
            try (ExecutorService background = Executors.newSingleThreadExecutor()) {
                Future<?> collection = background.submit(() -> {
                    while (!done.get()) {
                        performances.upsert(Stream.of("c", "a", "b").map(this::listed).toList(), Instant.now());
                        performances.deleteUnusedEndedBefore(today().minusDays(90));
                    }
                });
                try {
                    assertEquals(List.of(200, 200, 200, 200, 200, 200), together(work));
                } finally {
                    done.set(true);
                }
                collection.get();
            }
        }
    }

    private int writeEverything(String token, long tripId, String body) throws Exception {
        assertEquals(201, add(token, tripId, body));
        long place = jdbcTemplate.queryForObject("SELECT id FROM trip_places WHERE trip_id = ?", Long.class, tripId);
        String path = "/api/v1/trips/" + tripId + "/places/" + place;
        assertEquals(200, mockMvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, token)
                .header(HttpHeaders.IF_MATCH, "\"" + tripVersion(tripId) + "\"")
                .contentType(MediaType.APPLICATION_JSON).content("{\"sortOrder\":3}")).andReturn().getResponse().getStatus());
        assertEquals(204, mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, token)
                .header(HttpHeaders.IF_MATCH, "\"" + tripVersion(tripId) + "\"")).andReturn().getResponse().getStatus());
        return add(token, tripId, body);
    }

    /** 첫 작업이 {@code id} 행을 기다리고 둘째 작업도 시작한 뒤에 행을 풀어 준다. */
    private void assertFinishTogether(
            String table, long id, Callable<Integer> first, Callable<Integer> second, List<Integer> expected)
            throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbcTemplate.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", id);
                results.add(executor.submit(first));
                sleep(500);
                results.add(executor.submit(second));
                sleep(500);
            });
            assertEquals(expected, List.of(results.get(0).get(), results.get(1).get()));
        }
    }

    /** 두 요청이 담을 대상을 잠그기 직전까지 가게 한 뒤 함께 풀어 준다. */
    private void assertAddedTogether(String table, String field, long first, long second) throws Exception {
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbcTemplate.queryForList("SELECT id FROM " + table + " WHERE id IN (?, ?) FOR UPDATE", first, second);
                results.add(executor.submit(() -> add(bearer, mine, body(field, first))));
                results.add(executor.submit(() -> add(otherBearer, others, body(field, second))));
                sleep(700);
            });
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
        }
        assertEquals(List.of(201, 201), statuses);
        for (long trip : new long[] {mine, others}) {
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM trip_places WHERE trip_id = ?", Integer.class, trip));
        }
    }

    /** 상태 코드만 본다. 교착은 500이다. */
    private int add(String token, long tripId, String body) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/api/v1/trips/" + tripId + "/places")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        return response.getStatus();
    }

    private static String body(String field, long id) {
        return "{\"" + field + "\":\"" + id + "\"}";
    }

    private long attraction(String suffix) {
        jdbcTemplate.update("INSERT INTO attractions (external_content_id, region_id, name, synced_at, created_at,"
                + " updated_at) VALUES (?, (SELECT id FROM regions WHERE code = '1'), ?, NOW(), NOW(), NOW())",
                prefix + suffix, suffix);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM attractions WHERE external_content_id = ?", Long.class, prefix + suffix);
    }

    private long performance(String suffix, int day) {
        LocalDate date = today().plusDays(day);
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO performances (external_id, name, start_date, end_date, last_seen_at,"
                + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                prefix + suffix, suffix, Date.valueOf(date), Date.valueOf(date), now, now, now);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM performances WHERE external_id = ?", Long.class, prefix + suffix);
    }

    private Listed listed(String suffix) {
        LocalDate date = today().plusDays(1);
        return new Listed(prefix + suffix, suffix, null, null, null, null, date, date);
    }

    private static <T> List<T> together(List<Callable<T>> tasks) throws Exception {
        CyclicBarrier start = new CyclicBarrier(tasks.size());
        try (ExecutorService executor = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
