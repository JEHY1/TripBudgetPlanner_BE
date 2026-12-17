package com.ssafy.planner.controller;

import com.ssafy.planner.dto.IdempotencyOperationResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.IdempotencyOperationService;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1")
public class IdempotencyOperationController {
    /** 진행 중 응답의 재조회 간격(초). 계약 문서 7.3의 `Retry-After: 2`와 같다. */
    static final long RETRY_AFTER_SECONDS = 2;

    private final IdempotencyOperationService service;

    IdempotencyOperationController(IdempotencyOperationService service) {
        this.service = service;
    }

    @GetMapping("/idempotency-operations/{key}")
    ResponseEntity<IdempotencyOperationResponse> lookup(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String key,
            @RequestParam
                    @NotBlank
                    @Pattern(regexp = IdempotencyOperationService.SCOPE_PATTERN)
                    String operationScope) {
        IdempotencyOperationResponse response = service.lookup(principal.userId(), key, operationScope);
        if ("IN_PROGRESS".equals(response.state())) {
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(RETRY_AFTER_SECONDS))
                    .body(response);
        }
        return ResponseEntity.ok(response);
    }
}
