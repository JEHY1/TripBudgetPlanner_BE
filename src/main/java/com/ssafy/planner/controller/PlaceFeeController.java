package com.ssafy.planner.controller;

import com.ssafy.planner.dto.AttractionFeeResponse;
import com.ssafy.planner.dto.PlaceFeesResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.PlaceFeeService;
import com.ssafy.planner.service.RequestValues;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 담은 장소의 입장료 안내(결정 D47). */
@RestController
@RequestMapping("/api/v1")
public class PlaceFeeController {
    private final PlaceFeeService service;

    PlaceFeeController(PlaceFeeService service) {
        this.service = service;
    }

    @GetMapping("/trips/{tripId}/place-fees")
    PlaceFeesResponse tripFees(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestParam String from,
            @RequestParam String to) {
        return service.tripFees(principal.userId(), RequestValues.parsePathId(tripId), from, to);
    }

    @GetMapping("/attractions/{attractionId}/fee")
    AttractionFeeResponse attractionFee(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String attractionId) {
        return service.attractionFee(principal.userId(), RequestValues.parsePathId(attractionId));
    }
}
