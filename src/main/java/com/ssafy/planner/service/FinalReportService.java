package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.model.ReportRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ReportRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 최종(final) 리포트 저장. 여행 완료 처리와 같은 트랜잭션에서 호출한다(여행 행은 호출자가 잠근 상태).
 * 여행마다 final 리포트는 하나다. 완료 → 재개 → 다시 완료하면 같은 행을 새 집계로 바꾼다(결정 D39).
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
     * 이미 있으면 id를 유지한 채 내용을 바꾼다. 완료 상태로 실제로 바뀐 요청에서만 부른다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void save(TripRecord completedTrip, LocalDate reportDate) {
        ReportSummaryResponse summary = calculator.summarize(completedTrip, reportDate);
        String snapshot;
        try {
            snapshot = objectMapper.writeValueAsString(summary);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Report snapshot could not be serialized.", exception);
        }
        Instant now = clock.instant();
        // 없는 행을 바로 UPDATE하면 gap lock이 잡혀 다른 여행의 첫 완료와 교착할 수 있으므로 먼저 조회한다.
        Optional<ReportRecord> existing = reportRepository.list(completedTrip.id(), "final", 0, 1).stream().findFirst();
        if (existing.isPresent()) {
            reportRepository.update(
                    existing.get().id(), reportDate, completedTrip.version(), snapshot, now);
        } else {
            reportRepository.insert(
                    completedTrip.id(), "final", reportDate, completedTrip.version(), snapshot, now);
        }
    }
}
