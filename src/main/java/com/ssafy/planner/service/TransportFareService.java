package com.ssafy.planner.service;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.dto.TransportFaresResponse;
import com.ssafy.planner.dto.TransportFaresResponse.Departure;
import com.ssafy.planner.dto.TransportFaresResponse.Freshness;
import com.ssafy.planner.dto.TransportFaresResponse.Option;
import com.ssafy.planner.dto.TransportFaresResponse.State;
import com.ssafy.planner.dto.TransportNodeResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.external.TransportApiClient;
import com.ssafy.planner.external.TransportApiClient.Page;
import com.ssafy.planner.external.TransportApiException;
import com.ssafy.planner.external.TransportApiException.Kind;
import com.ssafy.planner.model.TransportFareRecord;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.model.TransportNodeRecord;
import com.ssafy.planner.model.TransportTrip;
import com.ssafy.planner.repository.TransportFareCacheRepository;
import com.ssafy.planner.repository.TransportNodeRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 한 수단, 한 방향, 하루의 공식 기준 운임 조회(결정 D44).
 *
 * <p>고속버스는 이름이 같은 터미널의 코드를 모두 조회해 합친다. 일부 코드만 실패하면 `incomplete`로 알린다.
 * 제공처가 아직 주지 않는 먼 날짜는 오늘 운임을 `REFERENCE`로 준다. 장애나 한도 초과면 같은 날짜에 14일 안에
 * 받은 값을 쓰고, 보여 줄 것이 없을 때만 오류다. 트랜잭션을 열지 않아 외부 호출 중에 DB 연결을 잡지 않는다.
 */
@Service
public class TransportFareService {
    static final Duration SAVED_FOR = Duration.ofDays(14);
    private static final Duration FRESH_FOR = Duration.ofHours(24);
    private static final Duration EMPTY_FRESH_FOR = Duration.ofHours(6);
    private static final int MAX_DAYS_AHEAD = 365;
    private static final int MAX_PAGES = 5;
    private static final int MAX_CONSECUTIVE_FAILURES = 2;
    private static final Logger LOGGER = LoggerFactory.getLogger(TransportFareService.class);

    private final TransportProperties properties;
    private final TransportNodeRepository nodes;
    private final TransportFareCacheRepository cache;
    private final TransportApiClient client;
    private final TransportCaller caller;
    private final Clock clock;
    private final Map<Lookup, CompletableFuture<TransportFareRecord>> inFlight = new ConcurrentHashMap<>();

    TransportFareService(
            TransportProperties properties,
            TransportNodeRepository nodes,
            TransportFareCacheRepository cache,
            TransportApiClient client,
            TransportCaller caller,
            Clock clock) {
        this.properties = properties;
        this.nodes = nodes;
        this.cache = cache;
        this.client = client;
        this.caller = caller;
        this.clock = clock;
    }

    public TransportFaresResponse fares(long userId, long originId, long destinationId, String rawDate) {
        LocalDate today = LocalDate.now(clock);
        LocalDate date = parseDate(rawDate, today);
        if (!properties.enabled()) {
            throw ApiException.priceSourceUnavailable();
        }
        caller.requireRequestAllowed(userId);
        TransportNodeRecord origin = nodes.find(originId).orElseThrow(ApiException::notFound);
        TransportNodeRecord destination = nodes.find(destinationId).orElseThrow(ApiException::notFound);
        List<TransportNodeRecord> origins = nodes.findCodes(origin);
        List<TransportNodeRecord> destinations = nodes.findCodes(destination);
        if (origins.isEmpty() || destinations.isEmpty()) {
            throw ApiException.notFound();
        }
        if (origin.mode() != destination.mode()) {
            throw ApiException.validation("destinationId", "MODE_MISMATCH", "같은 교통수단의 출발지와 도착지를 골라 주세요.");
        }
        if (origins.contains(destination)) {
            throw ApiException.validation("destinationId", "SAME_AS_ORIGIN", "출발지와 도착지가 같습니다.");
        }

        List<Lookup> lookups = new ArrayList<>();
        boolean reference = date.isAfter(today.plusDays(properties.searchableDays(origin.mode())));
        LocalDate basisDate = reference ? today : date;
        for (TransportNodeRecord from : origins) {
            for (TransportNodeRecord to : destinations) {
                lookups.add(new Lookup(from, to, basisDate));
            }
        }
        Result result = lookUp(userId, lookups);
        if (reference && result.records().isEmpty()) {
            result = latestSaved(lookups, result);
        }
        // 확인한 코드에는 편이 없고 나머지는 실패했으면 "편이 없다"고 말할 수 없다
        if (result.failure() != null && result.records().stream().allMatch(record -> record.trips().isEmpty())) {
            throw switch (result.failure()) {
                case QUOTA -> ApiException.priceSourceLimitExceeded(secondsUntilTomorrow());
                case AUTH -> properties.hasServiceKey()
                        ? ApiException.priceSourceError() : ApiException.priceSourceUnavailable();
                case RATE_LIMITED, TEMPORARY -> ApiException.priceSourceError();
            };
        }
        return respond(origin, destination, date, reference, result);
    }

    /** 코드 쌍마다 저장 값, 외부 조회, 오래된 저장 값 순서로 찾는다. */
    private Result lookUp(long userId, List<Lookup> lookups) {
        long deadline = System.nanoTime() + properties.lookupTimeout().toNanos();
        List<TransportFareRecord> records = new ArrayList<>();
        Kind failure = null;
        Kind stopped = null;
        int consecutiveFailures = 0;
        for (Lookup lookup : lookups) {
            Optional<TransportFareRecord> fresh = findFresh(lookup);
            if (fresh.isPresent()) {
                records.add(fresh.get());
                continue;
            }
            Kind reason = stopped;
            if (reason == null && System.nanoTime() > deadline) {
                reason = Kind.TEMPORARY;
            }
            if (reason == null) {
                try {
                    records.add(fetchShared(userId, lookup));
                    consecutiveFailures = 0;
                    continue;
                } catch (TransportApiException exception) {
                    reason = exception.kind();
                    LOGGER.warn("Transport fare lookup failed: mode={} code={}", lookup.origin().mode(), exception.code());
                    if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES
                            || reason == Kind.QUOTA || reason == Kind.AUTH) {
                        stopped = reason;
                    }
                }
            }
            Optional<TransportFareRecord> saved =
                    cache.find(lookup.origin().id(), lookup.destination().id(), lookup.date(), savedSince());
            if (saved.isPresent()) {
                records.add(saved.get());
            } else {
                failure = failure == null || failure == reason ? reason : Kind.TEMPORARY;
            }
        }
        return new Result(records, failure);
    }

    /** 오늘 운임을 하나도 받지 못한 참고 조회는 가장 최근 운행일 하나의 저장 값을 쓴다. */
    private Result latestSaved(List<Lookup> lookups, Result failed) {
        Optional<LocalDate> latest = lookups.stream()
                .map(lookup -> cache.latestFareDate(
                        lookup.origin().id(), lookup.destination().id(), lookup.date(), savedSince()))
                .flatMap(Optional::stream)
                .max(Comparator.naturalOrder());
        if (latest.isEmpty()) {
            return failed;
        }
        List<TransportFareRecord> records = lookups.stream()
                .map(lookup -> cache.find(lookup.origin().id(), lookup.destination().id(), latest.get(), savedSince()))
                .flatMap(Optional::stream)
                .toList();
        return new Result(records, records.size() == lookups.size() ? null : failed.failure());
    }

    /** 같은 코드 쌍과 날짜를 동시에 찾으면 한 번만 부르고 결과를 나눠 쓴다. */
    private TransportFareRecord fetchShared(long userId, Lookup lookup) {
        CompletableFuture<TransportFareRecord> mine = new CompletableFuture<>();
        CompletableFuture<TransportFareRecord> running = inFlight.putIfAbsent(lookup, mine);
        if (running != null) {
            try {
                return running.get(properties.lookupTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof TransportApiException cause) {
                    if (TransportCaller.USER_LIMIT.equals(cause.code())) {
                        // 다른 사용자의 한도다
                        return fetchShared(userId, lookup);
                    }
                    throw cause;
                }
                throw new TransportApiException(Kind.TEMPORARY, "SHARED_LOOKUP_FAILED");
            } catch (TimeoutException exception) {
                throw new TransportApiException(Kind.TEMPORARY, "TIMEOUT");
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new TransportApiException(Kind.TEMPORARY, "INTERRUPTED");
            }
        }
        try {
            // 앞 요청이 방금 저장하고 끝났을 수 있다
            TransportFareRecord record = findFresh(lookup).orElseGet(() -> fetch(userId, lookup));
            inFlight.remove(lookup, mine);
            mine.complete(record);
            return record;
        } catch (RuntimeException exception) {
            inFlight.remove(lookup, mine);
            mine.completeExceptionally(exception);
            throw exception;
        }
    }

    /** 끝까지 받았을 때만 저장한다. */
    private TransportFareRecord fetch(long userId, Lookup lookup) {
        if (!properties.hasServiceKey()) {
            throw new TransportApiException(Kind.AUTH, "NO_SERVICE_KEY");
        }
        TransportMode mode = lookup.origin().mode();
        List<TransportTrip> trips = new ArrayList<>();
        for (int page = 1; ; page++) {
            int number = page;
            Page<TransportTrip> result = caller.call(mode, userId, () -> client.trips(
                    mode, lookup.origin().externalId(), lookup.destination().externalId(), lookup.date(), number));
            trips.addAll(result.items());
            if (result.last()) {
                break;
            }
            if (page == MAX_PAGES) {
                throw new TransportApiException(Kind.TEMPORARY, "TOO_MANY_PAGES");
            }
        }
        TransportFareRecord record = new TransportFareRecord(lookup.origin().id(), lookup.destination().id(),
                lookup.date(), trips, clock.instant().truncatedTo(ChronoUnit.MILLIS));
        cache.save(record);
        return record;
    }

    private Optional<TransportFareRecord> findFresh(Lookup lookup) {
        return cache.find(lookup.origin().id(), lookup.destination().id(), lookup.date(),
                        clock.instant().minus(FRESH_FOR))
                .filter(this::isFresh);
    }

    private boolean isFresh(TransportFareRecord record) {
        Duration limit = record.trips().isEmpty() ? EMPTY_FRESH_FOR : FRESH_FOR;
        return !record.fetchedAt().isBefore(clock.instant().minus(limit));
    }

    private TransportFaresResponse respond(
            TransportNodeRecord origin, TransportNodeRecord destination, LocalDate date, boolean reference,
            Result result) {
        List<TransportFareRecord> records = result.records();
        LocalDateTime now = LocalDateTime.now(clock);
        Map<Grade, List<TransportTrip>> groups = new LinkedHashMap<>();
        records.stream()
                .flatMap(record -> record.trips().stream())
                // 요청한 날이 오늘이면 이미 떠난 편을 뺀다. 참고 운임은 시각을 주지 않으므로 그대로 쓴다
                .filter(trip -> reference || trip.departAt().isAfter(now))
                .sorted(Comparator.comparing(TransportTrip::departAt))
                .forEach(trip -> groups.computeIfAbsent(Grade.of(trip), key -> new ArrayList<>()).add(trip));
        List<Option> options = groups.entrySet().stream()
                .sorted(Comparator
                        .comparing((Map.Entry<Grade, List<TransportTrip>> entry) -> entry.getKey().fare(),
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(entry -> entry.getValue().getFirst().departAt())
                        .thenComparing(entry -> entry.getKey().name()))
                .map(entry -> new Option(entry.getKey().name(), entry.getKey().fare(), reference
                        ? List.of()
                        : entry.getValue().stream()
                                .map(trip -> new Departure(offset(trip.departAt()), offset(trip.arriveAt())))
                                .distinct()
                                .toList()))
                .toList();
        boolean fresh = records.stream().allMatch(this::isFresh);
        return new TransportFaresResponse(
                origin.mode(),
                TransportNodeResponse.of(origin),
                TransportNodeResponse.of(destination),
                date,
                options.isEmpty() ? State.NO_RESULT : reference ? State.REFERENCE : State.FARES,
                records.getFirst().serviceDate(),
                fresh ? Freshness.FRESH : Freshness.SAVED,
                records.stream().map(TransportFareRecord::fetchedAt).min(Comparator.naturalOrder()).orElseThrow(),
                result.failure() != null,
                options);
    }

    private static LocalDate parseDate(String rawDate, LocalDate today) {
        LocalDate date = RequestValues.parseDateOrNull(rawDate);
        if (date == null) {
            throw ApiException.validation("date", "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다.");
        }
        if (date.isBefore(today) || date.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw ApiException.validation("date", "RANGE", "오늘부터 365일 안의 날짜를 골라 주세요.");
        }
        return date;
    }

    private Instant savedSince() {
        return clock.instant().minus(SAVED_FOR);
    }

    private long secondsUntilTomorrow() {
        return Math.max(1, Duration.between(
                clock.instant(), LocalDate.now(clock).plusDays(1).atStartOfDay(clock.getZone())).toSeconds());
    }

    private static String offset(LocalDateTime time) {
        return time == null ? null : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(time.atOffset(ZoneOffset.ofHours(9)));
    }

    /** 코드 한 쌍과 운행일. */
    private record Lookup(TransportNodeRecord origin, TransportNodeRecord destination, LocalDate date) {
    }

    /** 찾은 코드 쌍의 운행과, 찾지 못한 것이 있으면 그 이유. */
    private record Result(List<TransportFareRecord> records, Kind failure) {
    }

    /** KTX는 차량 종류마다 이름이 다르지만 같은 상품이라 하나로 묶는다. */
    private record Grade(String name, Long fare) {
        static Grade of(TransportTrip trip) {
            return new Grade(trip.grade().startsWith("KTX") ? "KTX" : trip.grade(), trip.fare());
        }
    }
}
