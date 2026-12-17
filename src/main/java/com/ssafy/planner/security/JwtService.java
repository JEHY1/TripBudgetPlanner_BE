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
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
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

    public IssuedAccessToken issue(UserAccount user) {
        Instant issuedAt = Instant.now();
        Instant expiresAt = issuedAt.plus(accessTokenTtl);
        String token = Jwts.builder()
                .subject(Long.toString(user.id()))
                .claim("tokenType", "access")
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
        return new IssuedAccessToken(token, accessTokenTtl.toSeconds());
    }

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
            if (userId <= 0) {
                return Optional.empty();
            }
            return Optional.of(new AuthPrincipal(userId));
        } catch (JwtException | IllegalArgumentException exception) {
            return Optional.empty();
        }
    }
}
