package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 풀보다 많은 동시 요청(결정 D48). 운영과 같은 커넥션 풀(5개, 대기 10초)에서
 * 나가기, 내보내기, 여행 삭제가 겹쳐도 모두 정해진 시간 안에 끝나고 5xx가 없으며, 그동안 다른 요청도 응답해야 한다.
 */
@TestPropertySource(properties = {
    "ssafy.trip-sharing.enabled=true",
    "spring.datasource.hikari.maximum-pool-size=5",
    "spring.datasource.hikari.connection-timeout=10000"
})
class TripSharingConcurrencyIntegrationTest extends ApiIntegrationTestSupport {
    private static final int PEOPLE = 12;
    private static final int ROUNDS = 3;
    /** 한 묶음이 끝나야 하는 시간. 풀 대기(10초)보다 짧게 잡아 커넥션을 기다리다 끝나는 경우도 실패로 본다. */
    private static final Duration BURST_LIMIT = Duration.ofSeconds(8);
    /** 묶음이 도는 동안 다른 요청(health, 여행 목록)이 응답해야 하는 시간. */
    private static final Duration PROBE_LIMIT = Duration.ofSeconds(3);

    /** 여러 여행에서 나가기, 내보내기, 여행 삭제가 한꺼번에 와도 모두 끝나고 5xx가 없다. */
    @Test
    void leavingRemovingAndDeletingAcrossManyTripsAtOnceAllSucceed() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            List<Callable<MvcResult>> calls = new ArrayList<>();
            List<Long> trips = new ArrayList<>();
            for (int i = 0; i < PEOPLE / 2; i++) {
                long owner = insertUser();
                long tripId = insertTrip(owner, today(), today());
                trips.add(tripId);
                long leaving = insertUser();
                long removed = insertUser();
                insertMember(tripId, leaving);
                insertMember(tripId, removed);
                calls.add(request(() -> delete("/api/v1/trips/" + tripId + "/members/me"), leaving, null));
                calls.add(request(() -> delete("/api/v1/trips/" + tripId + "/members/" + removed), owner, null));
            }
            for (int i = 0; i < 4; i++) {
                long owner = insertUser();
                long doomed = insertTrip(owner, today(), today());
                insertMember(doomed, insertUser());
                insertPendingLink(doomed, owner);
                long version = tripVersion(doomed);
                calls.add(request(() -> delete("/api/v1/trips/" + doomed).header(HttpHeaders.IF_MATCH, quoted(version)),
                        owner, null));
            }
            requireAll(burst("leave-remove-delete", calls), 204);
            for (long trip : trips) {
                assertEquals(0L, jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM trip_members WHERE trip_id = ?", Long.class, trip));
            }
        }
    }

    // ---- 도움 ----

    private void insertPendingLink(long tripId, long inviter) {
        jdbcTemplate.update(
                "INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, token_hash, status, expires_at,"
                        + " created_at) VALUES (?, ?, 'LINK', UNHEX(SHA2(?, 256)), 'PENDING', NOW(3) + INTERVAL 1 DAY,"
                        + " NOW(3))",
                tripId, inviter, UUID.randomUUID().toString());
    }


    private static List<Integer> indexes() {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < PEOPLE; i++) {
            list.add(i);
        }
        return list;
    }

    private interface Builder {
        MockHttpServletRequestBuilder build();
    }

    private Callable<MvcResult> request(Builder builder, long userId, String json) {
        String auth = bearerFor(userId);
        return () -> {
            MockHttpServletRequestBuilder request = builder.build()
                    .header(HttpHeaders.AUTHORIZATION, auth)
                    .header("Idempotency-Key", UUID.randomUUID().toString());
            if (json != null) {
                request.contentType(MediaType.APPLICATION_JSON).content(json);
            }
            return mockMvc.perform(request).andReturn();
        };
    }

    private MvcResult created(Callable<MvcResult> call) throws Exception {
        MvcResult result = call.call();
        assertEquals(201, result.getResponse().getStatus(), body(result));
        return result;
    }

    /**
     * 요청들을 한꺼번에 보내고, 그동안 health와 여행 목록을 계속 읽는다. 모두 {@link #BURST_LIMIT} 안에 끝나고
     * 다른 요청이 {@link #PROBE_LIMIT} 안에 응답해야 한다.
     */
    private List<MvcResult> burst(String name, List<Callable<MvcResult>> calls) throws Exception {
        String probeAuth = bearerFor(insertUser());
        ExecutorService executor = Executors.newFixedThreadPool(calls.size() + 1);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong slowestProbe = new AtomicLong();
        List<String> probeFailures = Collections.synchronizedList(new ArrayList<>());
        try {
            CyclicBarrier barrier = new CyclicBarrier(calls.size());
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> call : calls) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return call.call();
                }));
            }
            Future<?> probe = executor.submit(() -> {
                while (running.get()) {
                    for (MockHttpServletRequestBuilder request : List.of(
                            get("/actuator/health"),
                            get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, probeAuth))) {
                        long started = System.nanoTime();
                        try {
                            int status = mockMvc.perform(request).andReturn().getResponse().getStatus();
                            if (status != 200) {
                                probeFailures.add(status + "");
                            }
                        } catch (Exception exception) {
                            probeFailures.add(exception.getClass().getSimpleName());
                        }
                        slowestProbe.accumulateAndGet(System.nanoTime() - started, Math::max);
                    }
                    Thread.sleep(100);
                }
                return null;
            });
            long deadline = System.nanoTime() + BURST_LIMIT.toNanos();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                long left = Math.max(1, deadline - System.nanoTime());
                try {
                    results.add(future.get(left, TimeUnit.NANOSECONDS));
                } catch (java.util.concurrent.TimeoutException timeout) {
                    throw new AssertionError(name + ": requests did not finish within " + BURST_LIMIT);
                }
            }
            running.set(false);
            probe.get(PROBE_LIMIT.toSeconds() + 10, TimeUnit.SECONDS);
            assertTrue(probeFailures.isEmpty(), name + ": other requests failed " + probeFailures);
            assertTrue(slowestProbe.get() < PROBE_LIMIT.toNanos(),
                    name + ": other requests took " + Duration.ofNanos(slowestProbe.get()).toMillis() + "ms");
            return results;
        } finally {
            running.set(false);
            executor.shutdownNow();
        }
    }

    private static void requireAll(List<MvcResult> results, int status) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (MvcResult result : results) {
            if (result.getResponse().getStatus() != status) {
                wrong.add(result.getResponse().getStatus() + " " + body(result));
            }
        }
        assertTrue(wrong.isEmpty(), wrong.size() + " of " + results.size() + " failed: " + wrong);
    }

    private static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String id(MvcResult result) {
        return JsonPath.read(body(result), "$.id");
    }

    private static String token(MvcResult result) {
        return JsonPath.read(body(result), "$.token");
    }

    private String loginId(long id) {
        return jdbcTemplate.queryForObject("SELECT login_id FROM users WHERE id = ?", String.class, id);
    }
}
