package com.ssafy.planner.controller;

import com.ssafy.planner.dto.InvitationListResponse;
import com.ssafy.planner.dto.InvitationTokenRequest;
import com.ssafy.planner.dto.InviteeLoginIdRequest;
import com.ssafy.planner.dto.InviteeLookupResponse;
import com.ssafy.planner.dto.LinkPreviewResponse;
import com.ssafy.planner.dto.ReceivedInvitationListResponse;
import com.ssafy.planner.dto.ReceivedInvitationResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.security.ClientAddressResolver;
import com.ssafy.planner.service.TripInvitationService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 앱 초대와 링크 초대(결정 D48). */
@RestController
@RequestMapping("/api/v1")
public class TripInvitationController {
    private final TripInvitationService service;
    private final ClientAddressResolver clientAddressResolver;

    TripInvitationController(
            TripInvitationService service,
            ClientAddressResolver clientAddressResolver) {
        this.service = service;
        this.clientAddressResolver = clientAddressResolver;
    }

    @PostMapping("/trips/{tripId}/invitee-lookup")
    InviteeLookupResponse lookup(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @Valid @RequestBody InviteeLoginIdRequest request) {
        return service.lookup(principal.userId(), Ids.parse(tripId), request);
    }

    @PostMapping("/trips/{tripId}/invitations")
    ResponseEntity<?> invite(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody InviteeLoginIdRequest request) {
        long id = Ids.parse(tripId);
        return service.invite(principal.userId(), id, idempotencyKey, request, "/api/v1/trips/" + id + "/invitations");
    }

    @PostMapping("/trips/{tripId}/invitation-links")
    ResponseEntity<?> createLink(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        long id = Ids.parse(tripId);
        return service.createLink(principal.userId(), id, idempotencyKey, "/api/v1/trips/" + id + "/invitation-links");
    }

    @GetMapping("/trips/{tripId}/invitations")
    InvitationListResponse listSent(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId) {
        return service.listSent(principal.userId(), Ids.parse(tripId));
    }

    @DeleteMapping("/trips/{tripId}/invitations/{invitationId}")
    ResponseEntity<Void> cancel(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String tripId,
            @PathVariable String invitationId) {
        service.cancel(principal.userId(), Ids.parse(tripId), Ids.parse(invitationId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/invitations/received")
    ReceivedInvitationListResponse listReceived(@AuthenticationPrincipal AuthPrincipal principal) {
        return service.listReceived(principal.userId());
    }

    @GetMapping("/invitations/{invitationId}")
    ReceivedInvitationResponse getReceived(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String invitationId) {
        return service.getReceived(principal.userId(), Ids.parse(invitationId));
    }

    @PostMapping("/invitations/{invitationId}/accept")
    ResponseEntity<?> accept(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String invitationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        long id = Ids.parse(invitationId);
        return service.accept(principal.userId(), id, idempotencyKey, "/api/v1/invitations/" + id + "/accept");
    }

    @PostMapping("/invitations/{invitationId}/decline")
    ResponseEntity<Void> decline(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String invitationId) {
        service.decline(principal.userId(), Ids.parse(invitationId));
        return ResponseEntity.noContent().build();
    }

    /** 로그인 없이 연다. 로그인 API와 같은 규칙(CORS 허용 출처, 쿠키를 쓰지 않음)이고 IP마다 횟수를 센다. */
    @PostMapping("/invitation-links/preview")
    LinkPreviewResponse preview(@Valid @RequestBody InvitationTokenRequest request, HttpServletRequest servletRequest) {
        return service.preview(request, clientAddressResolver.resolve(servletRequest));
    }

    @PostMapping("/invitation-links/accept")
    ResponseEntity<?> acceptLink(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody InvitationTokenRequest request) {
        return service.acceptLink(principal.userId(), idempotencyKey, request, "/api/v1/invitation-links/accept");
    }
}
