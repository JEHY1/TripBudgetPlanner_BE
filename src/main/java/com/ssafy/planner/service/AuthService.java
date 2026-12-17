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
import com.ssafy.planner.security.JwtService;
import com.ssafy.planner.security.SecretDigests;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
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
                loginId.toLowerCase(Locale.ROOT),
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
        byte[] familyId = uuidBytes(UUID.randomUUID());
        repository.createRefreshSession(
                account.id(),
                digests.refreshTokenHash(refreshToken),
                familyId,
                now,
                now.plus(refreshTokenTtl));
        IssuedAccessToken accessToken = jwtService.issue(account);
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
        return new RefreshOutcome(jwtService.issue(user.get()), rotatedToken);
    }

    @Transactional
    public void logout(long userId, String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        repository.findRefreshSessionForUpdate(digests.refreshTokenHash(rawRefreshToken))
                .filter(session -> session.userId() == userId && session.revokedAt() == null)
                .ifPresent(session -> repository.revokeRefreshSession(session.id(), Instant.now(), null));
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

    private static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }
}
