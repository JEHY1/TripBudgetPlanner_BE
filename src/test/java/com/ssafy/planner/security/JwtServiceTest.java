package com.ssafy.planner.security;
import com.ssafy.planner.model.IssuedAccessToken;
import com.ssafy.planner.model.UserAccount;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {
    private static final String SECRET = "a-test-secret-with-at-least-thirty-two-bytes";

    private final JwtService jwtService = new JwtService(SECRET, 15);

    @Test
    void issuesAndAuthenticatesAccessToken() {
        UserAccount user = new UserAccount(42, "traveler", "hash", "Traveler", false);

        UUID sessionId = UUID.randomUUID();
        IssuedAccessToken issued = jwtService.issue(user, sessionId);
        AuthPrincipal principal = jwtService.authenticate(issued.value()).orElseThrow();

        assertEquals(42, principal.userId());
        assertEquals(sessionId, principal.sessionId());
        assertEquals(900, issued.expiresInSeconds());
    }

    /** 세션 확인을 도입하기 전에 발급한 토큰은 세션을 알 수 없어 거절한다(FE는 refresh로 새 토큰을 받는다). */
    @Test
    void rejectsTokenWithoutValidSessionId() {
        for (String sid : new String[] {null, "not-a-uuid"}) {
            String token = Jwts.builder()
                    .subject("42")
                    .claim("tokenType", "access")
                    .claim("sid", sid)
                    .expiration(Date.from(Instant.now().plusSeconds(60)))
                    .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                    .compact();
            assertTrue(jwtService.authenticate(token).isEmpty());
        }
    }

    @Test
    void rejectsExpiredForgedAndNonAccessTokens() {
        String expired = Jwts.builder()
                .subject("42")
                .claim("tokenType", "access")
                .expiration(Date.from(Instant.now().minusSeconds(1)))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
        String wrongType = Jwts.builder()
                .subject("42")
                .claim("tokenType", "refresh")
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
        String forged = Jwts.builder()
                .subject("42")
                .claim("tokenType", "access")
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(
                        "another-test-secret-with-at-least-thirty-two-bytes".getBytes(StandardCharsets.UTF_8)),
                        Jwts.SIG.HS256)
                .compact();

        assertTrue(jwtService.authenticate(expired).isEmpty());
        assertTrue(jwtService.authenticate(wrongType).isEmpty());
        assertTrue(jwtService.authenticate(forged).isEmpty());
    }
}
