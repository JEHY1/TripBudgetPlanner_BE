package com.ssafy.planner.controller;

import com.ssafy.planner.dto.NotificationFeedResponse;
import com.ssafy.planner.dto.NotificationPreferencesRequest;
import com.ssafy.planner.dto.NotificationPreferencesResponse;
import com.ssafy.planner.dto.NotificationResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.NotificationService;
import com.ssafy.planner.service.RequestValues;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class NotificationController {
    private final NotificationService notificationService;

    NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/notifications")
    NotificationFeedResponse feed(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return notificationService.feed(principal.userId(), cursor, limit, unreadOnly);
    }

    @GetMapping("/notifications/{notificationId}")
    NotificationResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String notificationId) {
        return notificationService.get(principal.userId(), RequestValues.parsePathId(notificationId));
    }

    @PatchMapping("/notifications/{notificationId}/read")
    NotificationResponse markRead(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String notificationId) {
        return notificationService.markRead(principal.userId(), RequestValues.parsePathId(notificationId));
    }

    @GetMapping("/users/me/notification-preferences")
    NotificationPreferencesResponse preferences(@AuthenticationPrincipal AuthPrincipal principal) {
        return notificationService.preferences(principal.userId());
    }

    @PutMapping("/users/me/notification-preferences")
    NotificationPreferencesResponse replacePreferences(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody NotificationPreferencesRequest request) {
        return notificationService.replacePreferences(principal.userId(), request);
    }
}
