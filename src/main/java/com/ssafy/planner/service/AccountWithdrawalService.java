package com.ssafy.planner.service;

import com.ssafy.planner.dto.WithdrawalRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.UserAccount;
import com.ssafy.planner.repository.AccountWithdrawalRepository;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.repository.LoginRateLimiter;
import com.ssafy.planner.repository.NotificationRepository;
import com.ssafy.planner.repository.ReceiptImageDeletionRepository;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 회원 탈퇴(결정 D38). 유예 기간 없이 사용자와 연결된 모든 행을 실제로 지운다.
 * <ol>
 *   <li>비밀번호 확인: 로그인과 같은 한도(D25)를 쓴다. 실패 횟수가 남도록 삭제와 다른 트랜잭션이다.</li>
 *   <li>삭제: 한 트랜잭션. 멤버가 있는 내 여행은 먼저 가장 먼저 참여한 멤버에게 넘기고 알린다(결정 D48). 사용자 행과 여행 행을 잠가 진행 중인 쓰기를 기다리고 새 쓰기를 막는다.
 *       영수증 이미지는 되돌릴 수 없으므로 지울 목록만 함께 저장하고 커밋 뒤 {@link ReceiptRetentionService}가 지운다.</li>
 *   <li>커밋 뒤: 이미 발송을 시작한 웹 푸시가 끝나기를 기다려, 응답한 뒤에는 푸시가 나가지 않게 한다.</li>
 * </ol>
 */
@Service
public class AccountWithdrawalService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountWithdrawalService.class);
    private static final int MAX_ATTEMPTS = 5;
    private static final int MYSQL_DEADLOCK = 1213;

    private final AuthRepository authRepository;
    private final AccountWithdrawalRepository withdrawalRepository;
    private final ReceiptImageDeletionRepository imageDeletions;
    private final LoginRateLimiter loginRateLimiter;
    private final PasswordEncoder passwordEncoder;
    private final WebPushDispatcher webPushDispatcher;
    private final NotificationRepository notificationRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate verification;
    private final TransactionTemplate deletion;

    AccountWithdrawalService(
            AuthRepository authRepository,
            AccountWithdrawalRepository withdrawalRepository,
            ReceiptImageDeletionRepository imageDeletions,
            LoginRateLimiter loginRateLimiter,
            PasswordEncoder passwordEncoder,
            WebPushDispatcher webPushDispatcher,
            NotificationRepository notificationRepository,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this.authRepository = authRepository;
        this.withdrawalRepository = withdrawalRepository;
        this.imageDeletions = imageDeletions;
        this.loginRateLimiter = loginRateLimiter;
        this.passwordEncoder = passwordEncoder;
        this.webPushDispatcher = webPushDispatcher;
        this.notificationRepository = notificationRepository;
        this.objectMapper = objectMapper;
        this.verification = new TransactionTemplate(transactionManager);
        this.deletion = new TransactionTemplate(transactionManager);
        // 여러 표를 한꺼번에 지우는 동안 다른 사용자의 쓰기를 막는 간격 잠금을 줄인다.
        // 새 행은 사용자·여행 행 잠금이 막으므로 격리 수준을 낮춰도 빠지는 행이 없다.
        this.deletion.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void withdraw(long userId, WithdrawalRequest request, String clientAddress) {
        UserAccount account = authRepository.findUserById(userId).orElseThrow(ApiException::unauthorized);
        String loginIdKey = authRepository.loginIdCollationKey(account.loginId());

        Verification verified = Objects.requireNonNull(verification.execute(
                status -> verify(account, loginIdKey, request.currentPassword(), clientAddress)));
        if (verified.retryAfterSeconds() > 0) {
            throw ApiException.rateLimited(
                    verified.retryAfterSeconds(), "비밀번호 확인 횟수를 초과했습니다. 잠시 후 다시 시도해 주세요.");
        }
        if (!verified.matches()) {
            throw wrongPassword();
        }

        switch (deleteWithRetry(account, loginIdKey)) {
            case ALREADY_GONE -> throw ApiException.unauthorized();
            case PASSWORD_CHANGED -> throw wrongPassword();
            case DELETED -> {
                webPushDispatcher.awaitSendsTo(userId);
                LOGGER.info("Account withdrawal completed");
            }
        }
    }

    private Verification verify(UserAccount account, String loginIdKey, String password, String clientAddress) {
        Instant now = Instant.now();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.lock(
                loginIdKey, clientAddress == null || clientAddress.isBlank() ? "unknown" : clientAddress, now);
        if (attempt.retryAfterSeconds() > 0) {
            return new Verification(false, attempt.retryAfterSeconds());
        }
        boolean matches = password.getBytes(StandardCharsets.UTF_8).length <= 72
                && passwordEncoder.matches(password, account.passwordHash());
        if (matches) {
            loginRateLimiter.recordSuccess(attempt, now);
        } else {
            loginRateLimiter.recordFailure(attempt, now);
        }
        return new Verification(matches, 0);
    }

    /**
     * 잠금 순서가 반대인 작업(여행을 잠근 채 알림을 넣는 예산 판정·23:00 배치, 토큰 갱신)과 교착하면 MySQL이 한쪽을
     * 되돌린다. 탈퇴가 되돌려졌으면 처음부터 다시 한다.
     */
    private Result deleteWithRetry(UserAccount account, String loginIdKey) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Objects.requireNonNull(deletion.execute(status -> delete(account, loginIdKey)));
            } catch (DataAccessException exception) {
                if (attempt >= MAX_ATTEMPTS || !isDeadlock(exception)) {
                    throw exception;
                }
            }
        }
    }

    private Result delete(UserAccount account, String loginIdKey) {
        long userId = account.id();
        // 로그인은 한도 행을 잡은 채 세션을 넣는다. 같은 순서로 잡아, 먼저 시작한 로그인의 세션까지 지운다.
        loginRateLimiter.forgetLogin(loginIdKey);
        loginRateLimiter.forget(IdempotencyOperationService.RATE_LIMIT_SCOPE, Long.toString(userId));
        loginRateLimiter.forget(TransportCaller.REQUEST_SCOPE, Long.toString(userId));
        loginRateLimiter.forget(TransportCaller.CALL_SCOPE, Long.toString(userId));
        loginRateLimiter.forget(AttractionFeeFetcher.CALL_SCOPE, Long.toString(userId));
        for (String scope : List.of(TripInvitationService.LOOKUP_SHORT_SCOPE, TripInvitationService.LOOKUP_DAY_SCOPE,
                TripInvitationService.INVITE_DAY_SCOPE, TripInvitationService.LINK_ACCEPT_SCOPE)) {
            loginRateLimiter.forget(scope, Long.toString(userId));
        }
        Optional<String> passwordHash = withdrawalRepository.lockUser(userId);
        if (passwordHash.isEmpty()) {
            return Result.ALREADY_GONE;
        }
        if (!passwordHash.get().equals(account.passwordHash())) {
            return Result.PASSWORD_CHANGED;
        }
        withdrawalRepository.lockTrips(userId);
        Instant now = Instant.now();
        List<AccountWithdrawalRepository.Transfer> transfers = withdrawalRepository.transferSharedTrips(userId, now);
        imageDeletions.enqueueAllOf(userId, now);
        withdrawalRepository.deleteAll(userId);
        transfers.forEach(transfer -> notifyNewOwner(transfer, now));
        return Result.DELETED;
    }

    /** 넘겨받은 사람에게 알린다(결정 D48). 설정과 관계없이 인앱으로 만들고 웹 푸시는 그 사람이 켰을 때 커밋 뒤 보낸다. */
    private void notifyNewOwner(AccountWithdrawalRepository.Transfer transfer, Instant now) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(Map.of("tripName", transfer.tripName()));
        } catch (JacksonException exception) {
            throw new IllegalStateException("Notification payload could not be serialized.", exception);
        }
        notificationRepository.insertIfAbsent(
                        transfer.newOwnerId(), transfer.tripId(), null, "TRIP_OWNERSHIP_TRANSFERRED",
                        "trip:" + transfer.tripId() + ":owner:" + transfer.newOwnerId(),
                        "여행을 넘겨받았어요",
                        "'" + transfer.tripName() + "' 여행을 만든 사람이 탈퇴해 이제 이 여행을 관리해요",
                        payload, now)
                .ifPresent(id -> webPushDispatcher.dispatchAfterCommit(id, transfer.newOwnerId()));
    }

    private static boolean isDeadlock(DataAccessException exception) {
        return exception.getMostSpecificCause() instanceof SQLException cause
                && cause.getErrorCode() == MYSQL_DEADLOCK;
    }

    private static ApiException wrongPassword() {
        return ApiException.badRequest("INVALID_CURRENT_PASSWORD", "현재 비밀번호를 확인해 주세요.");
    }

    private enum Result {
        DELETED,
        ALREADY_GONE,
        PASSWORD_CHANGED
    }

    private record Verification(boolean matches, long retryAfterSeconds) {
    }
}
