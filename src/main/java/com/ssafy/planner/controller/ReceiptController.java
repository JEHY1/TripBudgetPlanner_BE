package com.ssafy.planner.controller;

import com.ssafy.planner.dto.ReceiptConfirmRequest;
import com.ssafy.planner.dto.ReceiptPageResponse;
import com.ssafy.planner.dto.ReceiptResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.ReceiptService;
import com.ssafy.planner.service.RequestValues;

import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/trips/{tripId}/receipts")
public class ReceiptController {
    private final ReceiptService receiptService;

    ReceiptController(ReceiptService receiptService) {
        this.receiptService = receiptService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> upload(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        long numericTripId = RequestValues.parsePathId(tripId);
        return receiptService.upload(
                principal.userId(), numericTripId, idempotencyKey, file, "/api/v1/trips/" + numericTripId + "/receipts");
    }

    @GetMapping
    ReceiptPageResponse list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return receiptService.list(principal.userId(), RequestValues.parsePathId(tripId), status, cursor, limit);
    }

    @GetMapping("/{receiptId}")
    ReceiptResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId) {
        return receiptService.get(
                principal.userId(), RequestValues.parsePathId(tripId), RequestValues.parsePathId(receiptId));
    }

    @DeleteMapping("/{receiptId}")
    ResponseEntity<Void> cancel(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId) {
        receiptService.cancel(principal.userId(), RequestValues.parsePathId(tripId), RequestValues.parsePathId(receiptId));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{receiptId}/retry")
    ResponseEntity<?> retry(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        long numericTripId = RequestValues.parsePathId(tripId);
        long numericReceiptId = RequestValues.parsePathId(receiptId);
        return receiptService.retry(
                principal.userId(),
                numericTripId,
                numericReceiptId,
                idempotencyKey,
                "/api/v1/trips/" + numericTripId + "/receipts/" + numericReceiptId + "/retry");
    }

    @PostMapping("/{receiptId}/confirm")
    ResponseEntity<?> confirm(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ReceiptConfirmRequest request) {
        long numericTripId = RequestValues.parsePathId(tripId);
        long numericReceiptId = RequestValues.parsePathId(receiptId);
        return receiptService.confirm(
                principal.userId(),
                numericTripId,
                numericReceiptId,
                idempotencyKey,
                request,
                "/api/v1/trips/" + numericTripId + "/receipts/" + numericReceiptId + "/confirm");
    }

    @GetMapping("/{receiptId}/image")
    ResponseEntity<byte[]> image(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId) {
        ReceiptService.ReceiptImage image = receiptService.image(
                principal.userId(), RequestValues.parsePathId(tripId), RequestValues.parsePathId(receiptId));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.mimeType()))
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(image.bytes());
    }

    @DeleteMapping("/{receiptId}/image")
    ResponseEntity<Void> deleteImage(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String receiptId) {
        receiptService.deleteImage(
                principal.userId(), RequestValues.parsePathId(tripId), RequestValues.parsePathId(receiptId));
        return ResponseEntity.noContent().build();
    }
}
