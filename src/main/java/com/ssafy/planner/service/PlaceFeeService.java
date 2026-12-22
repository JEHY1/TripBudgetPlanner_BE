package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.dto.AttractionFeeResponse;
import com.ssafy.planner.dto.AttractionFeeResponse.FeeState;
import com.ssafy.planner.dto.FeeResponse;
import com.ssafy.planner.dto.PerformanceDetailResponse.Status;
import com.ssafy.planner.dto.PerformanceResponse.PriceState;
import com.ssafy.planner.dto.PlaceFeesResponse;
import com.ssafy.planner.dto.PlaceFeesResponse.Availability;
import com.ssafy.planner.dto.PlaceFeesResponse.Item;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.AttractionFeeRecord;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.repository.AttractionFeeRepository;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.service.AttractionFeeFetcher.Outcome;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 담은 장소의 입장료 안내(결정 D47). 예산과 담은 장소는 바꾸지 않는다.
 * 트랜잭션을 열지 않아 외부 호출 중에 DB 연결을 잡지 않는다.
 */
@Service
public class PlaceFeeService {
    /** 요금 글이 실제로 채워져 있던 유형: 관광지, 문화시설, 축제. 나머지는 부르지 않는다. */
    private static final Set<String> SUPPORTED_TYPES = Set.of("12", "14", "15");
    private static final String FESTIVAL = "15";
    private static final Duration TEXT_FRESH_FOR = Duration.ofDays(30);
    private static final Duration EMPTY_FRESH_FOR = Duration.ofDays(7);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MIN_CALL_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration REQUEST_BUDGET = Duration.ofSeconds(8);
    private static final int MAX_CALLS_PER_REQUEST = 5;
    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    private static final int RETRY_AFTER_SECONDS = 1;
    private static final Logger LOGGER = LoggerFactory.getLogger(PlaceFeeService.class);

    private final TourApiProperties properties;
    private final TripAccess tripAccess;
    private final TripRepository tripRepository;
    private final AttractionFeeRepository repository;
    private final PerformanceRepository performances;
    private final PerformanceService performanceService;
    private final AttractionFeeFetcher fetcher;
    private final TransportCaller requestLimiter;
    private final Clock clock;
    private final AtomicBoolean collecting = new AtomicBoolean();

    PlaceFeeService(
            TourApiProperties properties,
            TripAccess tripAccess,
            TripRepository tripRepository,
            AttractionFeeRepository repository,
            PerformanceRepository performances,
            PerformanceService performanceService,
            AttractionFeeFetcher fetcher,
            TransportCaller requestLimiter,
            Clock clock) {
        this.properties = properties;
        this.tripAccess = tripAccess;
        this.tripRepository = tripRepository;
        this.repository = repository;
        this.performances = performances;
        this.performanceService = performanceService;
        this.fetcher = fetcher;
        this.requestLimiter = requestLimiter;
        this.clock = clock;
    }

    public AttractionFeeResponse attractionFee(long userId, long attractionId) {
        requireEnabled();
        requestLimiter.requireRequestAllowed(userId);
        AttractionFeeRecord attraction = repository.find(attractionId).orElseThrow(ApiException::notFound);
        LocalDate today = LocalDate.now(clock);
        Resolved resolved = new Lookup(userId).resolve(attraction, availability(attraction, today, LocalDate.MAX));
        return new AttractionFeeResponse(Long.toString(attractionId), resolved.state(), resolved.fee());
    }

    public PlaceFeesResponse tripFees(long userId, long tripId, String rawFrom, String rawTo) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = RequestValues.parseDateOrNull(rawFrom);
        LocalDate to = RequestValues.parseDateOrNull(rawTo);
        PerformanceService.requirePeriod(from, to, today);
        tripAccess.require(userId, tripId, TripPermission.READ);
        requireEnabled();
        requestLimiter.requireRequestAllowed(userId);

        LocalDate start = from.isBefore(today) ? today : from;
        List<TripPlaceRecord> places = tripRepository.listTripPlaces(tripId);
        Map<Long, AttractionFeeRecord> attractions = repository.findAll(
                        places.stream().map(TripPlaceRecord::attractionId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(AttractionFeeRecord::attractionId, Function.identity()));
        Map<Long, PerformanceRecord> saved = performances.findAll(
                        places.stream().map(TripPlaceRecord::performanceId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(PerformanceRecord::id, Function.identity()));

        Lookup lookup = new Lookup(userId);
        List<Item> items = new ArrayList<>();
        for (TripPlaceRecord place : places) {
            if (place.performanceId() != null) {
                items.add(performanceItem(place, saved.get(place.performanceId()), start, to));
            } else if (place.attractionId() != null) {
                AttractionFeeRecord attraction = attractions.get(place.attractionId());
                Availability availability = availability(attraction, start, to);
                items.add(attractionItem(place, availability, lookup.resolve(attraction, availability)));
            }
        }
        items.sort(Comparator.comparing((Item item) -> item.availability() != Availability.AVAILABLE)
                .thenComparing(item -> item.fee().sortAmount(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(item -> item.fee().priceState() == PriceState.UNCHECKED));
        boolean pending = items.stream().anyMatch(item -> item.feeState() == FeeState.PENDING);
        return new PlaceFeesResponse(start, to, pending ? RETRY_AFTER_SECONDS : null, items);
    }

    /** 끝나지 않은 여행에 담긴 장소의 안내를 오늘 남은 몫으로 미리 받는다. */
    public void collect() {
        if (!properties.isFeeEnabled() || !properties.hasServiceKey() || !collecting.compareAndSet(false, true)) {
            return;
        }
        try {
            Instant now = clock.instant();
            int saved = 0;
            int failures = 0;
            for (AttractionFeeRecord attraction : repository.findDueInOpenTrips(
                    LocalDate.now(clock), now.minus(TEXT_FRESH_FOR), now.minus(EMPTY_FRESH_FOR),
                    Math.max(0, properties.getFeeMaxCallsPerDay()))) {
                Outcome outcome = fetcher.fetch(attraction, null, CALL_TIMEOUT);
                if (outcome == Outcome.LIMITED || outcome == Outcome.ABORTED) {
                    break;
                }
                saved += outcome == Outcome.SAVED ? 1 : 0;
                failures = outcome == Outcome.FAILED ? failures + 1 : 0;
                if (failures == MAX_CONSECUTIVE_FAILURES) {
                    break;
                }
            }
            LOGGER.info("Attraction fee collection finished: saved={}", saved);
        } finally {
            collecting.set(false);
        }
    }

    private void requireEnabled() {
        if (!properties.isFeeEnabled()) {
            throw ApiException.priceSourceUnavailable();
        }
    }

    private static Availability availability(AttractionFeeRecord attraction, LocalDate from, LocalDate to) {
        boolean festival = FESTIVAL.equals(attraction.contentType());
        boolean dated = attraction.eventStartDate() != null && attraction.eventEndDate() != null;
        if (festival && dated && (attraction.eventEndDate().isBefore(from) || attraction.eventStartDate().isAfter(to))) {
            return Availability.OUTSIDE_PERIOD;
        }
        if (!attraction.active()) {
            return Availability.UNCONFIRMED;
        }
        return festival && !dated ? Availability.DATES_UNKNOWN : Availability.AVAILABLE;
    }

    private static Item attractionItem(TripPlaceRecord place, Availability availability, Resolved resolved) {
        AttractionFeeRecord attraction = resolved.attraction();
        boolean festival = FESTIVAL.equals(attraction.contentType());
        return new Item(Long.toString(place.id()), Long.toString(attraction.attractionId()), null, place.name(),
                festival ? attraction.eventStartDate() : null, festival ? attraction.eventEndDate() : null,
                availability, resolved.state(), resolved.fee());
    }

    private Item performanceItem(TripPlaceRecord place, PerformanceRecord performance, LocalDate from, LocalDate to) {
        Availability availability =
                performance.endDate().isBefore(from) || performance.startDate().isAfter(to) ? Availability.OUTSIDE_PERIOD
                        : PerformanceService.status(performance, clock) == Status.UNCONFIRMED ? Availability.UNCONFIRMED
                        : Availability.AVAILABLE;
        FeeResponse fee = performanceService.toFee(performance);
        return new Item(Long.toString(place.id()), null, Long.toString(performance.id()), place.name(),
                performance.startDate(), performance.endDate(), availability,
                fee.freshness() == FeeResponse.Freshness.FRESH ? FeeState.READY : FeeState.SKIPPED, fee);
    }

    private boolean isFresh(AttractionFeeRecord attraction) {
        return attraction.checkedAt() != null && attraction.checkedAt().isAfter(
                clock.instant().minus(attraction.feeText() == null ? EMPTY_FRESH_FOR : TEXT_FRESH_FOR));
    }

    private FeeResponse toFee(AttractionFeeRecord attraction) {
        FeeText.Fee read = AttractionFeeText.read(attraction.feeText());
        boolean checked = attraction.checkedAt() != null;
        return new FeeResponse(attraction.feeText(),
                checked ? PriceState.valueOf(read.state().name()) : PriceState.UNCHECKED,
                read.sortAmount(),
                read.suggestions().stream()
                        .map(item -> new FeeResponse.Suggestion(item.label(), item.amount())).toList(),
                read.suggestedAmount(), attraction.checkedAt(),
                !checked ? null : isFresh(attraction) ? FeeResponse.Freshness.FRESH : FeeResponse.Freshness.SAVED);
    }

    private record Resolved(AttractionFeeRecord attraction, FeeState state, FeeResponse fee) {
    }

    /** 요청 하나의 외부 조회. 부를 수 있는 횟수와 시간이 정해져 있고, 막히면 남은 장소는 부르지 않는다. */
    private final class Lookup {
        private final long userId;
        private final long deadline = System.nanoTime() + REQUEST_BUDGET.toNanos();
        private int calls;
        private int failures;
        private FeeState blocked;

        Lookup(long userId) {
            this.userId = userId;
        }

        Resolved resolve(AttractionFeeRecord attraction, Availability availability) {
            FeeState state = state(attraction, availability);
            AttractionFeeRecord current = attraction;
            if (state == null) {
                state = fetch(attraction);
                if (state == FeeState.READY) {
                    current = repository.find(attraction.attractionId()).orElseThrow(ApiException::notFound);
                }
            }
            return new Resolved(current, state, toFee(current));
        }

        /** 부르지 않고 정해지는 상태. 불러야 하면 null. */
        private FeeState state(AttractionFeeRecord attraction, Availability availability) {
            if (attraction.contentType() == null || !SUPPORTED_TYPES.contains(attraction.contentType())) {
                return FeeState.NOT_SUPPORTED;
            }
            if (isFresh(attraction)) {
                return FeeState.READY;
            }
            boolean open = availability == Availability.AVAILABLE || availability == Availability.DATES_UNKNOWN;
            return open && properties.hasServiceKey() ? null : FeeState.SKIPPED;
        }

        private FeeState fetch(AttractionFeeRecord attraction) {
            if (blocked != null) {
                return blocked;
            }
            Duration left = Duration.ofNanos(deadline - System.nanoTime());
            if (calls == MAX_CALLS_PER_REQUEST || left.compareTo(MIN_CALL_TIMEOUT) < 0) {
                return FeeState.PENDING;
            }
            Outcome outcome =
                    fetcher.fetch(attraction, userId, left.compareTo(CALL_TIMEOUT) < 0 ? left : CALL_TIMEOUT);
            if (outcome == Outcome.WAITING) {
                return FeeState.FAILED;
            }
            if (outcome != Outcome.BUSY) {
                calls++;
            }
            failures = outcome == Outcome.FAILED ? failures + 1 : 0;
            FeeState state = switch (outcome) {
                case SAVED -> FeeState.READY;
                case BUSY -> FeeState.PENDING;
                case LIMITED -> FeeState.LIMITED;
                case FAILED, UNREADABLE, WAITING, ABORTED -> FeeState.FAILED;
            };
            if (outcome == Outcome.LIMITED || outcome == Outcome.ABORTED || failures == MAX_CONSECUTIVE_FAILURES) {
                blocked = state;
            }
            return state;
        }
    }
}
