package com.ssafy.planner.controller;

import com.ssafy.planner.dto.ExpenseCreateRequest;
import com.ssafy.planner.dto.ExpensePageResponse;
import com.ssafy.planner.dto.ExpenseResponse;
import com.ssafy.planner.dto.ExpenseUpdateRequest;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.ExpenseService;
import com.ssafy.planner.service.RequestValues;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trips/{tripId}/expenses")
public class ExpenseController {
    private final ExpenseService expenseService;

    ExpenseController(ExpenseService expenseService) {
        this.expenseService = expenseService;
    }

    @GetMapping
    ExpensePageResponse list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword) {
        return expenseService.list(
                principal.userId(), RequestValues.parsePathId(tripId), page, size, from, to, category, keyword);
    }

    @PostMapping
    ResponseEntity<?> create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ExpenseCreateRequest request) {
        long numericTripId = RequestValues.parsePathId(tripId);
        return expenseService.create(
                principal.userId(),
                numericTripId,
                idempotencyKey,
                request,
                "/api/v1/trips/" + numericTripId + "/expenses");
    }

    @GetMapping("/{expenseId}")
    ResponseEntity<ExpenseResponse> get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String expenseId) {
        ExpenseResponse response = expenseService.get(
                principal.userId(), RequestValues.parsePathId(tripId), RequestValues.parsePathId(expenseId));
        return ResponseEntity.ok().eTag(RequestValues.etag(response.version())).body(response);
    }

    @PatchMapping("/{expenseId}")
    ResponseEntity<ExpenseResponse> update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String expenseId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody ExpenseUpdateRequest request) {
        ExpenseResponse response = expenseService.update(
                principal.userId(),
                RequestValues.parsePathId(tripId),
                RequestValues.parsePathId(expenseId),
                ifMatch,
                request);
        return ResponseEntity.ok().eTag(RequestValues.etag(response.version())).body(response);
    }

    @DeleteMapping("/{expenseId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String expenseId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        expenseService.delete(
                principal.userId(),
                RequestValues.parsePathId(tripId),
                RequestValues.parsePathId(expenseId),
                ifMatch);
        return ResponseEntity.noContent().build();
    }
}
