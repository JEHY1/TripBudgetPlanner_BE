package com.ssafy.planner.service;

import com.ssafy.planner.model.RefreshSession;
import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.security.AuthPrincipal;

import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * 액세스 토큰이 속한 로그인 세션이 아직 살아 있는지 확인한다(결정 D27).
 * 인증된 요청마다 SELECT 한 번이 실행되므로 트랜잭션을 열지 않는다(autocommit 조회 한 번, DB 왕복 1회).
 */
@Service
public class AuthSessionService {
    private final AuthRepository repository;

    AuthSessionService(AuthRepository repository) {
        this.repository = repository;
    }

    public boolean isActive(AuthPrincipal principal) {
        return repository.findLatestSessionInFamily(principal.sessionId())
                .filter(session -> session.userId() == principal.userId())
                .filter(session -> session.revokedAt() == null)
                .map(RefreshSession::expiresAt)
                .filter(expiresAt -> expiresAt.isAfter(Instant.now()))
                .isPresent();
    }
}
