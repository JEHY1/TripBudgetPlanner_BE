package com.ssafy.planner.service;
import com.ssafy.planner.dto.LoginRequest;
import com.ssafy.planner.model.LoginOutcome;
import com.ssafy.planner.model.RefreshOutcome;
import com.ssafy.planner.model.RefreshSession;
import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.security.JwtService;
import com.ssafy.planner.security.SecretDigests;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AuthServiceTest {
    private static final String SECRET = "a-test-secret-with-at-least-thirty-two-bytes";

    private AuthRepository repository;
    private LoginRateLimiter rateLimiter;
    private SecretDigests digests;
    private BCryptPasswordEncoder passwordEncoder;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        repository = mock(AuthRepository.class);
        rateLimiter = mock(LoginRateLimiter.class);
        digests = new SecretDigests(SECRET);
        when(repository.loginIdCollationKey(anyString())).thenAnswer(call -> call.getArgument(0));
        passwordEncoder = new BCryptPasswordEncoder(4);
        authService = new AuthService(
                repository,
                rateLimiter,
                digests,
                new JwtService(SECRET, 15),
                passwordEncoder,
                60);
    }

    @Test
    void loginStoresOnlyRefreshTokenHash() {
        UserAccount user = new UserAccount(
                7,
                "traveler",
                passwordEncoder.encode("strong-password"),
                "Traveler", false);
        when(rateLimiter.lock(anyString(), anyString(), any()))
                .thenReturn(new LoginRateLimiter.Attempt(null, new byte[32], 0));
        when(repository.findUserByLoginId("traveler")).thenReturn(Optional.of(user));
        when(repository.createRefreshSession(
                        eq(7L), any(byte[].class), any(UUID.class), any(), any()))
                .thenReturn(11L);

        LoginOutcome outcome = authService.login(
                new LoginRequest("traveler", "strong-password"),
                "127.0.0.1");

        assertTrue(outcome.succeeded());
        assertTrue(outcome.refreshToken().length() > 30);
        verify(repository).createRefreshSession(
                eq(7L),
                org.mockito.ArgumentMatchers.argThat(hash ->
                        java.util.Arrays.equals(hash, digests.refreshTokenHash(outcome.refreshToken()))),
                any(UUID.class),
                any(),
                any());
    }

    @Test
    void refreshRotatesTokenAndPersistsOnlyItsHash() {
        UUID familyId = UUID.randomUUID();
        RefreshSession session = new RefreshSession(
                5,
                7,
                familyId,
                Instant.now().plusSeconds(3600),
                null);
        UserAccount user = new UserAccount(7, "traveler", "hash", "Traveler", false);
        when(repository.findRefreshSessionForUpdate(any(byte[].class))).thenReturn(Optional.of(session));
        when(repository.findUserById(7)).thenReturn(Optional.of(user));
        when(repository.createRefreshSession(
                        eq(7L), any(byte[].class), eq(familyId), any(), any()))
                .thenReturn(6L);
        when(repository.revokeRefreshSession(eq(5L), any(), eq(6L))).thenReturn(true);

        RefreshOutcome outcome = authService.refresh("raw-existing-refresh-token");

        assertTrue(outcome.succeeded());
        assertNotEquals("raw-existing-refresh-token", outcome.refreshToken());
        verify(repository).createRefreshSession(
                eq(7L),
                org.mockito.ArgumentMatchers.argThat(hash ->
                        java.util.Arrays.equals(hash, digests.refreshTokenHash(outcome.refreshToken()))),
                eq(familyId),
                any(),
                any());
        verify(repository).revokeRefreshSession(eq(5L), any(), eq(6L));
    }

    @Test
    void reusedRefreshTokenRevokesItsEntireFamily() {
        UUID familyId = UUID.randomUUID();
        RefreshSession revoked = new RefreshSession(
                5,
                7,
                familyId,
                Instant.now().plusSeconds(3600),
                Instant.now().minusSeconds(1));
        when(repository.findRefreshSessionForUpdate(any(byte[].class))).thenReturn(Optional.of(revoked));

        RefreshOutcome outcome = authService.refresh("reused-refresh-token");

        assertFalse(outcome.succeeded());
        verify(repository).revokeRefreshFamily(eq(familyId), any());
    }

    @Test
    void invalidLoginIsNeutralAndRecordedForRateLimiting() {
        LoginRateLimiter.Attempt attempt = new LoginRateLimiter.Attempt(null, new byte[32], 0);
        when(rateLimiter.lock(anyString(), anyString(), any())).thenReturn(attempt);
        when(repository.findUserByLoginId("unknown")).thenReturn(Optional.empty());

        LoginOutcome outcome = authService.login(new LoginRequest("unknown", "wrong-password"), "127.0.0.1");

        assertFalse(outcome.succeeded());
        assertFalse(outcome.rateLimited());
        verify(rateLimiter).recordFailure(eq(attempt), any());
    }

    @Test
    void blockedLoginDoesNotLookUpAccount() {
        LoginRateLimiter.Attempt attempt = new LoginRateLimiter.Attempt(null, new byte[32], 90);
        when(rateLimiter.lock(anyString(), anyString(), any())).thenReturn(attempt);

        LoginOutcome outcome = authService.login(new LoginRequest("traveler", "password"), "127.0.0.1");

        assertTrue(outcome.rateLimited());
        verify(repository, org.mockito.Mockito.never()).findUserByLoginId(anyString());
    }
}
