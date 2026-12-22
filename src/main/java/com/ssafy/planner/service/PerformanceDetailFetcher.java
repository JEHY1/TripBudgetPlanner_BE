package com.ssafy.planner.service;

import com.ssafy.planner.external.PerformanceApiClient;
import com.ssafy.planner.external.PerformanceApiClient.Detail;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.service.PerformanceCaller.Purpose;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 공연 하나의 요금 안내와 링크를 받아 저장한다. 수집과 상세 조회가 함께 쓴다. */
@Component
class PerformanceDetailFetcher {
    private static final int MAX_PRICE_TEXT = 2000;

    private final PerformanceApiClient client;
    private final PerformanceCaller caller;
    private final PerformanceRepository repository;
    private final Clock clock;

    PerformanceDetailFetcher(
            PerformanceApiClient client, PerformanceCaller caller, PerformanceRepository repository, Clock clock) {
        this.client = client;
        this.caller = caller;
        this.repository = repository;
        this.clock = clock;
    }

    void fetch(PerformanceRecord performance, Purpose purpose) {
        Optional<Detail> detail = caller.call(purpose, () -> client.detail(performance.externalId()));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (detail.isEmpty()) {
            repository.markDetailEmpty(performance.id(), now);
            return;
        }
        String text = ExternalText.plain(detail.get().price(), MAX_PRICE_TEXT);
        FeeText.Fee fee = FeeText.read(text);
        repository.saveDetail(performance.id(), text, fee.state().name(), fee.sortAmount(),
                ExternalText.webUrl(detail.get().url()), now);
    }
}
