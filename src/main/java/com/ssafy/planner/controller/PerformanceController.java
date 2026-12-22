package com.ssafy.planner.controller;

import com.ssafy.planner.dto.PerformanceDetailResponse;
import com.ssafy.planner.dto.PerformancePageResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.PerformanceService;
import com.ssafy.planner.service.RequestValues;

import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/performances")
public class PerformanceController {
    private final PerformanceService performanceService;

    PerformanceController(PerformanceService performanceService) {
        this.performanceService = performanceService;
    }

    @GetMapping
    PerformancePageResponse search(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam(required = false) String regionId,
            @RequestParam(required = false)
                    @Size(max = 100, message = "검색어는 100자까지 쓸 수 있습니다.")
                    String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return performanceService.search(principal.userId(), from, to, regionId, keyword, page, size);
    }

    @GetMapping("/{performanceId}")
    PerformanceDetailResponse get(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String performanceId) {
        return performanceService.get(principal.userId(), RequestValues.parsePathId(performanceId));
    }
}
