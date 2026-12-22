package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportPageResponse;
import com.ssafy.planner.dto.ReportResponse;
import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.ReportRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ReportRepository;

import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class ReportService {
    private static final List<String> KINDS = List.of("daily", "final");

    private final ReportRepository repository;
    private final ReportCalculator calculator;
    private final TripAccess tripAccess;
    private final ObjectMapper objectMapper;

    ReportService(
            ReportRepository repository,
            ReportCalculator calculator,
            TripAccess tripAccess,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.calculator = calculator;
        this.tripAccess = tripAccess;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public ReportSummaryResponse summary(long userId, long tripId, String asOf) {
        LocalDate asOfDate = asOf == null ? tripAccess.today() : requireDate("asOf", asOf);
        TripRecord trip = tripAccess.read(userId, tripId, TripPermission.READ);
        return calculator.summarize(trip, asOfDate);
    }

    @Transactional(readOnly = true)
    public ReportResponse daily(long userId, long tripId, String date) {
        LocalDate reportDate = requireDate("date", date);
        tripAccess.reload(userId, tripId, TripPermission.READ);
        return repository.findLatest(tripId, "daily", reportDate)
                .map(this::toResponse)
                .orElseThrow(ApiException::notFound);
    }

    @Transactional(readOnly = true)
    public ReportPageResponse list(long userId, long tripId, String kind, int page, int size) {
        RequestValues.requirePage(page, size);
        if (kind != null && !KINDS.contains(kind)) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "kind", "INVALID_KIND", "리포트 종류는 daily 또는 final이어야 합니다.")));
        }
        tripAccess.reload(userId, tripId, TripPermission.READ);
        long total = repository.count(tripId, kind);
        List<ReportResponse> items = repository.list(tripId, kind, page, size).stream()
                .map(this::toResponse)
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
        return new ReportPageResponse(items, page, size, total, totalPages);
    }

    private ReportResponse toResponse(ReportRecord report) {
        try {
            return new ReportResponse(
                    Long.toString(report.id()),
                    report.kind(),
                    report.reportDate(),
                    report.sourceVersion(),
                    objectMapper.readTree(report.numericSnapshot()),
                    report.generatedAt());
        } catch (JacksonException exception) {
            throw new IllegalStateException("Stored report snapshot is invalid.", exception);
        }
    }

    private static LocalDate requireDate(String name, String value) {
        LocalDate date = RequestValues.parseDateOrNull(value);
        if (date == null) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    name, "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다.")));
        }
        return date;
    }
}
