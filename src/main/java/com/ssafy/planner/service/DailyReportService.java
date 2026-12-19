package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ReportRepository;
import com.ssafy.planner.repository.TripRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 23:00 Asia/Seoul 일일 리포트 스냅샷 생성(FR-RPT-01, FR-RPT-05).
 * 대상은 삭제·완료되지 않았고 기준일이 현재 여행 기간 안인 여행이다. 여행 행을 잠근 뒤
 * 같은 날짜의 daily 리포트가 이미 있으면 다시 만들지 않는다(재실행 멱등).
 * 리포트와 인앱 알림은 같은 트랜잭션에서 저장한다. 예산·권장액 알림은 지출 저장 직후 만들고
 * ({@link BudgetAlertService}) 여기서는 놓친 것만 만든다.
 */
@Service
public class DailyReportService {
    private static final Logger LOGGER = LoggerFactory.getLogger(DailyReportService.class);

    private final ReportRepository reportRepository;
    private final TripRepository tripRepository;
    private final ReportCalculator calculator;
    private final ReportNotificationGenerator notificationGenerator;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final Clock clock;

    DailyReportService(
            ReportRepository reportRepository,
            TripRepository tripRepository,
            ReportCalculator calculator,
            ReportNotificationGenerator notificationGenerator,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.reportRepository = reportRepository;
        this.tripRepository = tripRepository;
        this.calculator = calculator;
        this.notificationGenerator = notificationGenerator;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 기준일의 대상 여행마다 리포트를 만들고 새로 만든 건수를 돌려준다. 한 여행의 실패는 다른 여행을 막지 않는다. */
    public int generate(LocalDate reportDate) {
        List<Long> tripIds = reportRepository.findDailyReportTargets(reportDate);
        int created = 0;
        for (Long tripId : tripIds) {
            try {
                if (generateFor(tripId, reportDate)) {
                    created++;
                }
            } catch (RuntimeException exception) {
                LOGGER.error("Daily report failed for trip {} on {}: {}",
                        tripId, reportDate, exception.getClass().getName());
            }
        }
        LOGGER.info("Daily report {}: targets={}, created={}", reportDate, tripIds.size(), created);
        return created;
    }

    /** 한 여행의 리포트를 별도 트랜잭션으로 만든다. 새로 만들었으면 true. */
    public boolean generateFor(long tripId, LocalDate reportDate) {
        return Boolean.TRUE.equals(transactions.execute(status -> generateForTrip(tripId, reportDate).isPresent()));
    }

    /** 트랜잭션 안에서 한 여행의 리포트를 만든다. 이미 있거나 대상이 아니면 빈 값. */
    Optional<GeneratedReport> generateForTrip(long tripId, LocalDate reportDate) {
        Optional<TripRecord> locked = tripRepository.lockActiveTripById(tripId);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        TripRecord trip = locked.get();
        if (trip.completedAt() != null
                || reportDate.isBefore(trip.startDate())
                || reportDate.isAfter(trip.endDate())
                || reportRepository.findLatest(tripId, "daily", reportDate).isPresent()) {
            return Optional.empty();
        }
        ReportSummaryResponse summary = calculator.summarize(trip, reportDate);
        String snapshot;
        try {
            snapshot = objectMapper.writeValueAsString(summary);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Report snapshot could not be serialized.", exception);
        }
        long reportId = reportRepository.insert(
                tripId, "daily", reportDate, trip.version(), snapshot, clock.instant());
        notificationGenerator.createFor(reportId, trip, summary);
        return Optional.of(new GeneratedReport(reportId, trip, summary));
    }

    /** 새로 저장한 리포트. 알림 생성이 같은 트랜잭션에서 사용한다. */
    record GeneratedReport(long reportId, TripRecord trip, ReportSummaryResponse summary) {
    }
}
