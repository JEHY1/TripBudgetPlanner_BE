package com.ssafy.planner.controller;

import com.ssafy.planner.dto.ReportPageResponse;
import com.ssafy.planner.dto.ReportResponse;
import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.ReportService;
import com.ssafy.planner.service.RequestValues;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trips/{tripId}/reports")
public class ReportController {
    private final ReportService reportService;

    ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/summary")
    ReportSummaryResponse summary(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam(required = false) String asOf) {
        return reportService.summary(principal.userId(), RequestValues.parsePathId(tripId), asOf);
    }

    @GetMapping("/daily")
    ReportResponse daily(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam String date) {
        return reportService.daily(principal.userId(), RequestValues.parsePathId(tripId), date);
    }

    @GetMapping
    ReportPageResponse list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return reportService.list(principal.userId(), RequestValues.parsePathId(tripId), kind, page, size);
    }
}
