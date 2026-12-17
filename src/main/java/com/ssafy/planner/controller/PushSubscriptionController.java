package com.ssafy.planner.controller;

import com.ssafy.planner.dto.PushSubscriptionRequest;
import com.ssafy.planner.dto.PushSubscriptionResponse;
import com.ssafy.planner.dto.VapidPublicKeyResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.PushSubscriptionService;
import com.ssafy.planner.service.RequestValues;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 웹 푸시 VAPID 공개키 조회와 구독 등록·해제(계약 6.3). */
@RestController
@RequestMapping("/api/v1")
public class PushSubscriptionController {
    private final PushSubscriptionService pushSubscriptionService;

    PushSubscriptionController(PushSubscriptionService pushSubscriptionService) {
        this.pushSubscriptionService = pushSubscriptionService;
    }

    @GetMapping("/push/vapid-public-key")
    VapidPublicKeyResponse vapidPublicKey() {
        return pushSubscriptionService.vapidPublicKey();
    }

    @PutMapping("/users/me/push-subscriptions")
    ResponseEntity<PushSubscriptionResponse> register(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody PushSubscriptionRequest request) {
        PushSubscriptionService.Registration registration =
                pushSubscriptionService.register(principal.userId(), request);
        return ResponseEntity.status(registration.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(registration.subscription());
    }

    @DeleteMapping("/users/me/push-subscriptions/{subscriptionId}")
    ResponseEntity<Void> unregister(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String subscriptionId) {
        pushSubscriptionService.unregister(principal.userId(), RequestValues.parsePathId(subscriptionId));
        return ResponseEntity.noContent().build();
    }
}
