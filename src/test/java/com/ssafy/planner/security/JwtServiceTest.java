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
import org.junit.jupiter.api.Test;

class JwtServiceTest {
    private static final String SECRET = "a-test-secret-with-at-least-thirty-two-bytes";

    private final JwtService jwtService = new JwtService(SECRET, 15);

    @Test
    void issuesAndAuthenticatesAccessToken() {
        UserAccount user = new UserAccount(42, "traveler", "hash", "Traveler");

        IssuedAccessToken issued = jwtService.issue(user);
        AuthPrincipal principal = jwtService.authenticate(issued.value()).orElseThrow();

        assertEquals(42, principal.userId());
        assertEquals(900, issued.expiresInSeconds());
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
