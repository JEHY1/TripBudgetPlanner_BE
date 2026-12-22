package com.ssafy.planner.controller;

import com.ssafy.planner.dto.BudgetSummaryResponse;
import com.ssafy.planner.dto.BudgetUpdateRequest;
import com.ssafy.planner.dto.PlaceBudgetUpdateRequest;
import com.ssafy.planner.dto.TransportAdditionRequest;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.BudgetService;
import com.ssafy.planner.service.RequestValues;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trips/{tripId}")
public class BudgetController {
    private final BudgetService budgetService;

    BudgetController(BudgetService budgetService) {
        this.budgetService = budgetService;
    }

    @GetMapping("/budget")
    ResponseEntity<BudgetSummaryResponse> getBudget(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        BudgetSummaryResponse response = budgetService.getBudget(principal.userId(), RequestValues.parsePathId(tripId));
        return ResponseEntity.ok().eTag(RequestValues.etag(response.version())).body(response);
    }

    @PostMapping("/budget/transport-additions")
    ResponseEntity<?> addTransport(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody TransportAdditionRequest request) {
        long id = RequestValues.parsePathId(tripId);
        return budgetService.addTransport(
                principal.userId(), id, idempotencyKey, ifMatch, request,
                "/api/v1/trips/" + id + "/budget/transport-additions");
    }

    @PutMapping("/budget")
    ResponseEntity<BudgetSummaryResponse> replaceBudget(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody BudgetUpdateRequest request) {
        BudgetSummaryResponse response = budgetService.replaceBudget(
                principal.userId(), RequestValues.parsePathId(tripId), ifMatch, request);
        return ResponseEntity.ok().eTag(RequestValues.etag(response.version())).body(response);
    }

    @PutMapping("/places/{tripPlaceId}/budget")
    ResponseEntity<TripPlaceResponse> replacePlaceBudget(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String tripPlaceId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody PlaceBudgetUpdateRequest request) {
        BudgetService.PlaceBudgetResult result = budgetService.replacePlaceBudget(
                principal.userId(),
                RequestValues.parsePathId(tripId),
                RequestValues.parsePathId(tripPlaceId),
                ifMatch,
                request);
        return ResponseEntity.ok().eTag(RequestValues.etag(result.tripVersion())).body(result.place());
    }
}
