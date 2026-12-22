package com.ssafy.planner.service;
import com.ssafy.planner.dto.ChangePasswordRequest;
import com.ssafy.planner.dto.LoginRequest;
import com.ssafy.planner.dto.RegisterRequest;
import com.ssafy.planner.dto.UpdateProfileRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.IssuedAccessToken;
import com.ssafy.planner.model.LoginOutcome;
import com.ssafy.planner.model.RefreshOutcome;
import com.ssafy.planner.model.RefreshSession;
import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.model.UserResponse;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.security.JwtService;
import com.ssafy.planner.security.SecretDigests;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private static final String DUMMY_PASSWORD = "not-a-real-account-password";

    private final AuthRepository repository;
    private final LoginRateLimiter loginRateLimiter;
    private final SecretDigests digests;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final Duration refreshTokenTtl;
    private final String dummyPasswordHash;

    public AuthService(
            AuthRepository repository,
            LoginRateLimiter loginRateLimiter,
            SecretDigests digests,
            JwtService jwtService,
            PasswordEncoder passwordEncoder,
            @Value("${ssafy.jwt.refresh-expmin:43200}") long refreshExpiryMinutes) {
        if (refreshExpiryMinutes < 1) {
            throw new IllegalStateException("JWT refresh-token expiry must be positive.");
        }
        this.repository = repository;
        this.loginRateLimiter = loginRateLimiter;
        this.digests = digests;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
        this.refreshTokenTtl = Duration.ofMinutes(refreshExpiryMinutes);
        this.dummyPasswordHash = passwordEncoder.encode(DUMMY_PASSWORD);
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        String loginId = request.loginId().trim();
        String nickname = request.nickname().trim();
        if (nickname.isEmpty() || request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw ApiException.badRequest("INVALID_REGISTRATION", "가입 정보를 확인해 주세요.");
        }
        try {
            return repository.createUser(
                    loginId,
                    passwordEncoder.encode(request.password()),
                    nickname,
                    Instant.now()).response();
        } catch (DuplicateKeyException exception) {
            throw ApiException.conflict("LOGIN_ID_ALREADY_EXISTS", "이미 사용 중인 로그인 ID입니다.");
        }
    }

    @Transactional
    public LoginOutcome login(LoginRequest request, String clientAddress) {
        Instant now = Instant.now();
        String loginId = request.loginId().trim();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.lock(
                repository.loginIdCollationKey(loginId),
                clientAddress == null || clientAddress.isBlank() ? "unknown" : clientAddress,
                now);
        if (attempt.retryAfterSeconds() > 0) {
            return LoginOutcome.limited(attempt.retryAfterSeconds());
        }

        Optional<UserAccount> user = repository.findUserByLoginId(loginId);
        boolean passwordSupported = request.password().getBytes(StandardCharsets.UTF_8).length <= 72;
        String candidate = passwordSupported ? request.password() : DUMMY_PASSWORD;
        String hash = user.map(UserAccount::passwordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = passwordEncoder.matches(candidate, hash);
        if (!passwordSupported || user.isEmpty() || !passwordMatches) {
            loginRateLimiter.recordFailure(attempt, now);
            return LoginOutcome.rejected();
        }

        UserAccount account = user.get();
        loginRateLimiter.recordSuccess(attempt, now);
        String refreshToken = digests.newRefreshToken();
        UUID familyId = UUID.randomUUID();
        repository.createRefreshSession(
                account.id(),
                digests.refreshTokenHash(refreshToken),
                familyId,
                now,
                now.plus(refreshTokenTtl));
        IssuedAccessToken accessToken = jwtService.issue(account, familyId);
        return new LoginOutcome(
                account.response(),
                accessToken.value(),
                refreshToken,
                accessToken.expiresInSeconds(),
                0);
    }

    @Transactional
    public RefreshOutcome refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return RefreshOutcome.rejected();
        }
        Instant now = Instant.now();
        Optional<RefreshSession> match = repository.findRefreshSessionForUpdate(
                digests.refreshTokenHash(rawRefreshToken));
        if (match.isEmpty()) {
            return RefreshOutcome.rejected();
        }

        RefreshSession session = match.get();
        if (session.revokedAt() != null) {
            repository.revokeRefreshFamily(session.familyId(), now);
            return RefreshOutcome.rejected();
        }
        if (!session.expiresAt().isAfter(now)) {
            repository.revokeRefreshSession(session.id(), now, null);
            return RefreshOutcome.rejected();
        }

        Optional<UserAccount> user = repository.findUserById(session.userId());
        if (user.isEmpty()) {
            repository.revokeRefreshFamily(session.familyId(), now);
            return RefreshOutcome.rejected();
        }

        String rotatedToken = digests.newRefreshToken();
        long replacementId = repository.createRefreshSession(
                session.userId(),
                digests.refreshTokenHash(rotatedToken),
                session.familyId(),
                now,
                now.plus(refreshTokenTtl));
        if (!repository.revokeRefreshSession(session.id(), now, replacementId)) {
            repository.revokeRefreshFamily(session.familyId(), now);
            return RefreshOutcome.rejected();
        }
        return new RefreshOutcome(jwtService.issue(user.get(), session.familyId()), rotatedToken);
    }

    @Transactional
    public void logout(AuthPrincipal principal, String rawRefreshToken) {
        Instant now = Instant.now();
        // 액세스 토큰의 세션을 폐기한다. 쿠키가 없거나 이미 회전된 쿠키여도 이 세션의 토큰은 바로 거절된다.
        repository.revokeRefreshFamily(principal.sessionId(), now);
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        // 다른 탭에서 다시 로그인해 쿠키가 다른 세션을 가리키면 그 세션도 이 브라우저의 것이므로 함께 폐기한다.
        repository.findRefreshSessionForUpdate(digests.refreshTokenHash(rawRefreshToken))
                .filter(session -> session.userId() == principal.userId()
                        && !session.familyId().equals(principal.sessionId()))
                .ifPresent(session -> repository.revokeRefreshFamily(session.familyId(), now));
    }

    @Transactional(readOnly = true)
    public UserResponse currentUser(long userId) {
        return repository.findUserById(userId)
                .map(UserAccount::response)
                .orElseThrow(ApiException::unauthorized);
    }

    @Transactional
    public UserResponse updateNickname(long userId, UpdateProfileRequest request) {
        String nickname = request.nickname().trim();
        if (nickname.isEmpty() || !repository.updateNickname(userId, nickname, Instant.now())) {
            throw ApiException.badRequest("INVALID_PROFILE", "프로필 정보를 확인해 주세요.");
        }
        return currentUser(userId);
    }

    /** 튜토리얼을 끝까지 봤거나 건너뛰었다(결정 D49). 여러 번 불러도 결과가 같다. */
    @Transactional
    public void completeTutorial(long userId) {
        if (!repository.completeTutorial(userId, Instant.now())) {
            throw ApiException.unauthorized();
        }
    }

    @Transactional
    public boolean changePassword(long userId, ChangePasswordRequest request) {
        UserAccount account = repository.findUserById(userId).orElse(null);
        if (account == null
                || request.currentPassword().getBytes(StandardCharsets.UTF_8).length > 72
                || request.newPassword().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwordEncoder.matches(request.currentPassword(), account.passwordHash())) {
            return false;
        }
        boolean changed = repository.updatePassword(
                userId,
                account.passwordHash(),
                passwordEncoder.encode(request.newPassword()),
                Instant.now());
        if (changed) {
            repository.revokeAllUserSessions(userId, Instant.now());
        }
        return changed;
    }
}
