package com.ssafy.planner.controller;
import com.ssafy.planner.dto.RegionResponse;
import com.ssafy.planner.dto.TripCreateRequest;
import com.ssafy.planner.dto.TripPageResponse;
import com.ssafy.planner.dto.TripPlaceAddRequest;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.dto.TripPlaceUpdateRequest;
import com.ssafy.planner.dto.TripResponse;
import com.ssafy.planner.dto.TripUpdateRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.TripService;

import jakarta.validation.Valid;
import java.util.List;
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
@RequestMapping("/api/v1")
public class TripController {
    private final TripService tripService;

    TripController(TripService tripService) {
        this.tripService = tripService;
    }

    @GetMapping("/regions")
    List<RegionResponse> listRegions() {
        return tripService.listRegions();
    }

    @GetMapping("/trips")
    TripPageResponse listTrips(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status) {
        return tripService.listTrips(principal.userId(), page, size, status);
    }

    @PostMapping("/trips")
    ResponseEntity<?> createTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TripCreateRequest request) {
        return tripService.createTrip(
                principal.userId(),
                idempotencyKey,
                request,
                "/api/v1/trips");
    }

    @GetMapping("/trips/{tripId}")
    ResponseEntity<TripResponse> getTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        TripResponse response = tripService.getTrip(principal.userId(), parseId(tripId));
        return ResponseEntity.ok().eTag(TripService.etag(response.version())).body(response);
    }

    @PatchMapping("/trips/{tripId}")
    ResponseEntity<TripResponse> updateTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody TripUpdateRequest request) {
        TripResponse response =
                tripService.updateTrip(principal.userId(), parseId(tripId), ifMatch, request);
        return ResponseEntity.ok().eTag(TripService.etag(response.version())).body(response);
    }

    @DeleteMapping("/trips/{tripId}")
    ResponseEntity<Void> deleteTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        tripService.deleteTrip(principal.userId(), parseId(tripId), ifMatch);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/trips/{tripId}/complete")
    ResponseEntity<TripResponse> completeTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        TripResponse response = tripService.completeTrip(principal.userId(), parseId(tripId));
        return ResponseEntity.ok().eTag(TripService.etag(response.version())).body(response);
    }

    @PostMapping("/trips/{tripId}/reopen")
    ResponseEntity<TripResponse> reopenTrip(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        TripResponse response = tripService.reopenTrip(principal.userId(), parseId(tripId));
        return ResponseEntity.ok().eTag(TripService.etag(response.version())).body(response);
    }

    @GetMapping("/trips/{tripId}/places")
    List<TripPlaceResponse> listTripPlaces(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        return tripService.listTripPlaces(principal.userId(), parseId(tripId));
    }

    @PostMapping("/trips/{tripId}/places")
    ResponseEntity<?> addTripPlace(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TripPlaceAddRequest request) {
        long numericTripId = parseId(tripId);
        return tripService.addTripPlace(
                principal.userId(),
                numericTripId,
                idempotencyKey,
                request,
                "/api/v1/trips/" + numericTripId + "/places");
    }

    @PatchMapping("/trips/{tripId}/places/{tripPlaceId}")
    ResponseEntity<TripPlaceResponse> updateTripPlace(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String tripPlaceId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody TripPlaceUpdateRequest request) {
        long numericTripId = parseId(tripId);
        TripPlaceResponse response = tripService.updateTripPlace(
                principal.userId(),
                numericTripId,
                parseId(tripPlaceId),
                ifMatch,
                request);
        TripResponse trip = tripService.getTrip(principal.userId(), numericTripId);
        return ResponseEntity.ok().eTag(TripService.etag(trip.version())).body(response);
    }

    @DeleteMapping("/trips/{tripId}/places/{tripPlaceId}")
    ResponseEntity<Void> removeTripPlace(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String tripPlaceId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        long version = tripService.removeTripPlace(
                principal.userId(),
                parseId(tripId),
                parseId(tripPlaceId),
                ifMatch);
        return ResponseEntity.noContent().eTag(TripService.etag(version)).build();
    }

    private static long parseId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // Return the same client error for malformed and out-of-range IDs.
        }
        throw ApiException.badRequest("INVALID_ID", "ID는 양의 10진 문자열이어야 합니다.");
    }
}
