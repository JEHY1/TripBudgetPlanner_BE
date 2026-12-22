package com.ssafy.planner.controller;

import com.ssafy.planner.dto.TripMemberListResponse;
import com.ssafy.planner.dto.TripSharingStatusResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.TripSharingService;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 여행 함께 쓰기의 켜짐 확인과 멤버(결정 D48). */
@RestController
@RequestMapping("/api/v1")
public class TripSharingController {
    private final TripSharingService service;

    TripSharingController(TripSharingService service) {
        this.service = service;
    }

    @GetMapping("/trip-sharing")
    TripSharingStatusResponse status() {
        return service.status();
    }

    @GetMapping("/trips/{tripId}/members")
    TripMemberListResponse listMembers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        return service.listMembers(principal.userId(), Ids.parse(tripId));
    }

    @DeleteMapping("/trips/{tripId}/members/me")
    ResponseEntity<Void> leave(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        service.leave(principal.userId(), Ids.parse(tripId));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/trips/{tripId}/members/{userId}")
    ResponseEntity<Void> removeMember(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String userId) {
        service.removeMember(principal.userId(), Ids.parse(tripId), Ids.parse(userId));
        return ResponseEntity.noContent().build();
    }
}
