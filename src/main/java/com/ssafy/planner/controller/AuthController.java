package com.ssafy.planner.controller;
import com.ssafy.planner.dto.AccessTokenResponse;
import com.ssafy.planner.dto.ChangePasswordRequest;
import com.ssafy.planner.dto.LoginRequest;
import com.ssafy.planner.dto.LoginResponse;
import com.ssafy.planner.dto.RegisterRequest;
import com.ssafy.planner.dto.UpdateProfileRequest;
import com.ssafy.planner.dto.WithdrawalRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.IssuedAccessToken;
import com.ssafy.planner.model.LoginOutcome;
import com.ssafy.planner.model.RefreshOutcome;
import com.ssafy.planner.model.UserResponse;
import com.ssafy.planner.security.AuthCookieFactory;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.security.AuthRequestProtection;
import com.ssafy.planner.security.ClientAddressResolver;
import com.ssafy.planner.service.AccountWithdrawalService;
import com.ssafy.planner.service.AuthService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final AuthService authService;
    private final AccountWithdrawalService withdrawalService;
    private final AuthCookieFactory cookieFactory;
    private final AuthRequestProtection requestProtection;
    private final ClientAddressResolver clientAddressResolver;

    AuthController(
            AuthService authService,
            AccountWithdrawalService withdrawalService,
            AuthCookieFactory cookieFactory,
            AuthRequestProtection requestProtection,
            ClientAddressResolver clientAddressResolver) {
        this.authService = authService;
        this.withdrawalService = withdrawalService;
        this.cookieFactory = cookieFactory;
        this.requestProtection = requestProtection;
        this.clientAddressResolver = clientAddressResolver;
    }

    @PostMapping("/auth/register")
    ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    @PostMapping("/auth/login")
    ResponseEntity<LoginResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest) {
        LoginOutcome outcome = authService.login(request, clientAddressResolver.resolve(servletRequest));
        if (!outcome.succeeded()) {
            if (outcome.rateLimited()) {
                throw ApiException.rateLimited(outcome.retryAfterSeconds());
            }
            throw ApiException.invalidCredentials();
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.issue(outcome.refreshToken()).toString())
                .body(new LoginResponse(
                        outcome.accessToken(),
                        "Bearer",
                        outcome.expiresInSeconds(),
                        outcome.user()));
    }

    @PostMapping("/auth/refresh")
    ResponseEntity<AccessTokenResponse> refresh(
            HttpServletRequest request) {
        requestProtection.requireTrustedOrigin(request);
        String refreshToken = cookieFactory.readRefreshToken(request);
        RefreshOutcome outcome = authService.refresh(refreshToken);
        if (!outcome.succeeded()) {
            throw ApiException.unauthorized();
        }
        IssuedAccessToken token = outcome.accessToken();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.issue(outcome.refreshToken()).toString())
                .body(new AccessTokenResponse(token.value(), "Bearer", token.expiresInSeconds()));
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(
            @AuthenticationPrincipal AuthPrincipal principal,
            HttpServletRequest request) {
        requestProtection.requireTrustedOrigin(request);
        authService.logout(principal, cookieFactory.readRefreshToken(request));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString())
                .build();
    }

    @GetMapping("/users/me")
    UserResponse currentUser(@AuthenticationPrincipal AuthPrincipal principal) {
        return authService.currentUser(principal.userId());
    }

    @PatchMapping("/users/me")
    UserResponse updateProfile(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody UpdateProfileRequest request) {
        return authService.updateNickname(principal.userId(), request);
    }

    @PutMapping("/users/me/tutorial-completion")
    ResponseEntity<Void> completeTutorial(@AuthenticationPrincipal AuthPrincipal principal) {
        authService.completeTutorial(principal.userId());
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/users/me/password")
    ResponseEntity<Void> changePassword(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ChangePasswordRequest request) {
        if (!authService.changePassword(principal.userId(), request)) {
            throw ApiException.badRequest("INVALID_CURRENT_PASSWORD", "현재 비밀번호를 확인해 주세요.");
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/me/withdrawal")
    ResponseEntity<Void> withdraw(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody WithdrawalRequest request,
            HttpServletRequest servletRequest) {
        withdrawalService.withdraw(principal.userId(), request, clientAddressResolver.resolve(servletRequest));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString())
                .build();
    }
}
