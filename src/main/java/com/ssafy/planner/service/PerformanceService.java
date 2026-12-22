package com.ssafy.planner.service;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.dto.FeeResponse;
import com.ssafy.planner.dto.FeeResponse.Freshness;
import com.ssafy.planner.dto.PerformanceDetailResponse;
import com.ssafy.planner.dto.PerformanceDetailResponse.Status;
import com.ssafy.planner.dto.PerformancePageResponse;
import com.ssafy.planner.dto.PerformancePageResponse.Coverage;
import com.ssafy.planner.dto.PerformanceResponse;
import com.ssafy.planner.dto.PerformanceResponse.PriceState;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.external.PerformanceApiException;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.PerformanceRepository.Counts;
import com.ssafy.planner.repository.PerformanceRepository.Search;
import com.ssafy.planner.repository.PerformanceRepository.SyncState;
import com.ssafy.planner.service.PerformanceCaller.Purpose;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 공연 검색과 상세(결정 D46). 검색은 저장된 값만 쓴다. 트랜잭션을 열지 않아 외부 호출 중에 DB 연결을 잡지 않는다. */
@Service
public class PerformanceService {
    private static final Duration FEE_FRESH_FOR = Duration.ofHours(24);
    /** 목록에서 이만큼 빠져 있으면 확인되지 않는 공연으로 본다. */
    private static final Duration UNCONFIRMED_AFTER = Duration.ofHours(24);
    private static final int MAX_PERIOD_DAYS = 14;
    private static final int MAX_DAYS_AHEAD = 365;
    private static final Logger LOGGER = LoggerFactory.getLogger(PerformanceService.class);

    private final PerformanceProperties properties;
    private final PerformanceRepository repository;
    private final PerformanceDetailFetcher details;
    private final TransportCaller requestLimiter;
    private final Clock clock;
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();

    PerformanceService(
            PerformanceProperties properties,
            PerformanceRepository repository,
            PerformanceDetailFetcher details,
            TransportCaller requestLimiter,
            Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.details = details;
        this.requestLimiter = requestLimiter;
        this.clock = clock;
    }

    /** 켜져 있고, 키가 있거나 전에 모아 둔 공연이 있다. */
    public boolean available() {
        return properties.enabled() && (properties.hasServiceKey() || repository.findSyncState().isPresent());
    }

    public PerformancePageResponse search(
            long userId, String rawFrom, String rawTo, String rawRegionId, String keyword, int page, int size) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = RequestValues.parseDateOrNull(rawFrom);
        LocalDate to = RequestValues.parseDateOrNull(rawTo);
        requirePeriod(from, to, today);
        Long regionId = rawRegionId == null ? null : RequestValues.parseIdOrNull(rawRegionId);
        if (rawRegionId != null && regionId == null) {
            throw ApiException.badRequest("INVALID_REGION", "ID는 양의 10진 문자열이어야 합니다.");
        }
        RequestValues.requirePage(page, size);
        if (!available()) {
            throw ApiException.priceSourceUnavailable();
        }
        requestLimiter.requireRequestAllowed(userId);

        Search search = new Search(from.isBefore(today) ? today : from, to, regionId,
                keyword == null || keyword.isBlank() ? null : keyword.strip(),
                clock.instant().minus(UNCONFIRMED_AFTER));
        Counts counts = repository.count(search);
        List<PerformanceResponse> items = counts.total() == 0 ? List.of()
                : repository.search(search, page, size).stream().map(PerformanceService::toResponse).toList();
        Optional<SyncState> state = repository.findSyncState();
        return new PerformancePageResponse(items, page, size, counts.total(),
                (int) ((counts.total() + size - 1) / size), counts.unknown(), counts.unchecked(),
                state.map(SyncState::collectedThrough).orElse(null),
                state.map(SyncState::listCompletedAt).orElse(null), Coverage.PARTIAL);
    }

    /** 담은 공연도 열 수 있게 끝났거나 확인되지 않는 공연도 준다. */
    public PerformanceDetailResponse get(long userId, long performanceId) {
        if (!properties.enabled()) {
            throw ApiException.priceSourceUnavailable();
        }
        requestLimiter.requireRequestAllowed(userId);
        PerformanceRecord performance = repository.find(performanceId).orElseThrow(ApiException::notFound);
        if (properties.hasServiceKey() && status(performance, clock) != Status.ENDED && !isFresh(performance)
                && refreshing.add(performanceId)) {
            try {
                details.fetch(performance, Purpose.DETAIL_VIEW);
                performance = repository.find(performanceId).orElseThrow(ApiException::notFound);
            } catch (PerformanceApiException exception) {
                LOGGER.warn("Performance detail view failed, stored text used: code={}", exception.code());
            } finally {
                refreshing.remove(performanceId);
            }
        }
        return toDetail(performance);
    }

    /** 새로 담을 수 있는 공연은 AVAILABLE뿐이다. */
    static Status status(PerformanceRecord performance, Clock clock) {
        if (performance.endDate().isBefore(LocalDate.now(clock))) {
            return Status.ENDED;
        }
        Instant missingSince = performance.missingSince();
        return missingSince != null && !missingSince.isAfter(clock.instant().minus(UNCONFIRMED_AFTER))
                ? Status.UNCONFIRMED : Status.AVAILABLE;
    }

    /** 공연 검색과 담은 장소의 요금(결정 D47)이 함께 쓰는 비교 기간 규칙. */
    static void requirePeriod(LocalDate from, LocalDate to, LocalDate today) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        if (from == null) {
            errors.add(RequestValues.fieldError("from", "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다."));
        }
        if (to == null) {
            errors.add(RequestValues.fieldError("to", "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다."));
        }
        RequestValues.throwIfInvalid(errors);
        if (from.isAfter(to) || from.plusDays(MAX_PERIOD_DAYS - 1).isBefore(to)) {
            throw ApiException.validation("from", "RANGE", "기간은 첫날부터 14일 안으로 골라 주세요.");
        }
        if (to.isBefore(today) || to.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw ApiException.validation("to", "RANGE", "마지막 날은 오늘부터 365일 안이어야 합니다.");
        }
    }

    private boolean isFresh(PerformanceRecord performance) {
        return performance.detailCheckedAt() != null
                && performance.detailCheckedAt().isAfter(clock.instant().minus(FEE_FRESH_FOR));
    }

    private static PerformanceResponse toResponse(PerformanceRecord performance) {
        return new PerformanceResponse(
                Long.toString(performance.id()), performance.name(), performance.venueName(), regionId(performance),
                performance.sigunguName(), performance.genreName(), performance.startDate(), performance.endDate(),
                priceState(performance), performance.sortAmount());
    }

    FeeResponse toFee(PerformanceRecord performance) {
        FeeText.Fee read = FeeText.read(performance.priceText());
        return new FeeResponse(performance.priceText(), priceState(performance), performance.sortAmount(),
                read.suggestions().stream().map(item -> new FeeResponse.Suggestion(item.label(), item.amount())).toList(),
                read.suggestedAmount(), performance.detailCheckedAt(),
                performance.detailCheckedAt() == null ? null
                        : isFresh(performance) ? Freshness.FRESH : Freshness.SAVED);
    }

    private PerformanceDetailResponse toDetail(PerformanceRecord performance) {
        return new PerformanceDetailResponse(
                Long.toString(performance.id()), performance.name(), performance.venueName(), regionId(performance),
                performance.sigunguName(), performance.genreName(), performance.startDate(), performance.endDate(),
                status(performance, clock), toFee(performance), performance.linkUrl());
    }

    private static String regionId(PerformanceRecord performance) {
        return performance.regionId() == null ? null : Long.toString(performance.regionId());
    }

    private static PriceState priceState(PerformanceRecord performance) {
        return performance.priceState() == null ? PriceState.UNCHECKED : PriceState.valueOf(performance.priceState());
    }
}
