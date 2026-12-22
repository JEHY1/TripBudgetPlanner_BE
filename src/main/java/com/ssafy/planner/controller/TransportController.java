package com.ssafy.planner.controller;

import com.ssafy.planner.dto.PriceSourcesResponse;
import com.ssafy.planner.dto.TransportFaresResponse;
import com.ssafy.planner.dto.TransportNodeResponse;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.RequestValues;
import com.ssafy.planner.service.TransportFareService;
import com.ssafy.planner.service.TransportService;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1")
public class TransportController {
    private final TransportService transportService;
    private final TransportFareService fareService;

    TransportController(TransportService transportService, TransportFareService fareService) {
        this.transportService = transportService;
        this.fareService = fareService;
    }

    @GetMapping("/price-sources")
    PriceSourcesResponse priceSources() {
        return transportService.priceSources();
    }

    @GetMapping("/transport-nodes")
    List<TransportNodeResponse> searchNodes(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam TransportMode mode,
            @RequestParam
                    @NotBlank(message = "검색어를 입력해 주세요.")
                    @Size(max = 50, message = "검색어는 50자까지 쓸 수 있습니다.")
                    String keyword) {
        return transportService.searchNodes(principal.userId(), mode, keyword);
    }

    @GetMapping("/transport-fares")
    TransportFaresResponse fares(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam String originId,
            @RequestParam String destinationId,
            @RequestParam String date) {
        return fareService.fares(
                principal.userId(),
                RequestValues.parsePathId(originId),
                RequestValues.parsePathId(destinationId),
                date);
    }
}
