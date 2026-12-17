package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ReportRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 최종(final) 리포트 생성. 여행 완료 처리와 같은 트랜잭션에서 호출한다(여행 행은 호출자가 잠근 상태).
 * 여행마다 final 리포트는 한 번만 만든다. 완료 → 재개 → 다시 완료해도 새로 만들지 않는다.
 */
@Service
public class FinalReportService {
    private final ReportRepository reportRepository;
    private final ReportCalculator calculator;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    FinalReportService(
            ReportRepository reportRepository,
            ReportCalculator calculator,
            ObjectMapper objectMapper,
            Clock clock) {
        this.reportRepository = reportRepository;
        this.calculator = calculator;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 완료한 여행의 final 리포트를 `reportDate`(완료일, Asia/Seoul) 기준으로 저장한다.
     * 이미 있으면 만들지 않고 빈 값을 돌려준다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OptionalLong createIfAbsent(TripRecord completedTrip, LocalDate reportDate) {
        if (reportRepository.exists(completedTrip.id(), "final")) {
            return OptionalLong.empty();
        }
        ReportSummaryResponse summary = calculator.summarize(completedTrip, reportDate);
        String snapshot;
        try {
            snapshot = objectMapper.writeValueAsString(summary);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Report snapshot could not be serialized.", exception);
        }
        return OptionalLong.of(reportRepository.insert(
                completedTrip.id(), "final", reportDate, completedTrip.version(), snapshot, clock.instant()));
    }
}
