package com.ssafy.planner.security;
import com.ssafy.planner.model.IssuedAccessToken;
import com.ssafy.planner.model.UserAccount;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    /** 로그인 세션(refresh token family) ID. 로그아웃한 세션의 토큰을 거절하는 데 쓴다. */
    private static final String SESSION_CLAIM = "sid";

    private final SecretKey signingKey;
    private final Duration accessTokenTtl;

    public JwtService(
            @Value("${ssafy.jwt.secret-string}") String secret,
            @Value("${ssafy.jwt.access-expmin:15}") long accessExpiryMinutes) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes.");
        }
        if (accessExpiryMinutes < 1) {
            throw new IllegalStateException("JWT access-token expiry must be positive.");
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.accessTokenTtl = Duration.ofMinutes(accessExpiryMinutes);
    }

    public IssuedAccessToken issue(UserAccount user, UUID sessionId) {
        Instant issuedAt = Instant.now();
        Instant expiresAt = issuedAt.plus(accessTokenTtl);
        String token = Jwts.builder()
                .subject(Long.toString(user.id()))
                .claim("tokenType", "access")
                .claim(SESSION_CLAIM, sessionId.toString())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
        return new IssuedAccessToken(token, accessTokenTtl.toSeconds());
    }

    /** 서명·만료·형식만 확인한다. 세션이 살아 있는지는 AuthSessionService가 확인한다. `sid`가 없는 토큰은 거절한다. */
    public Optional<AuthPrincipal> authenticate(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            if (!"access".equals(claims.get("tokenType", String.class))) {
                return Optional.empty();
            }
            long userId = Long.parseLong(claims.getSubject());
            String sessionId = claims.get(SESSION_CLAIM, String.class);
            if (userId <= 0 || sessionId == null) {
                return Optional.empty();
            }
            return Optional.of(new AuthPrincipal(userId, UUID.fromString(sessionId)));
        } catch (JwtException | IllegalArgumentException exception) {
            return Optional.empty();
        }
    }
}
