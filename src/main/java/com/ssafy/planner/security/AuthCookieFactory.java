package com.ssafy.planner.security;
import com.ssafy.planner.config.AuthProperties;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class AuthCookieFactory {
    private static final String COOKIE_PATH = "/api/v1/auth";

    private final AuthProperties properties;
    private final Duration refreshTokenTtl;

    public AuthCookieFactory(
            AuthProperties properties,
            @Value("${ssafy.jwt.refresh-expmin:43200}") long refreshExpiryMinutes) {
        this.properties = properties;
        this.refreshTokenTtl = Duration.ofMinutes(refreshExpiryMinutes);
        if (!ListOfSupportedSameSite.contains(properties.getRefreshCookieSameSite())) {
            throw new IllegalStateException("Refresh cookie SameSite must be Strict, Lax, or None.");
        }
        if ("None".equalsIgnoreCase(properties.getRefreshCookieSameSite())
                && !properties.isRefreshCookieSecure()) {
            throw new IllegalStateException("SameSite=None refresh cookies require Secure.");
        }
        if (refreshExpiryMinutes < 1) {
            throw new IllegalStateException("JWT refresh-token expiry must be positive.");
        }
    }

    public ResponseCookie issue(String token) {
        return ResponseCookie.from(properties.getRefreshCookieName(), token)
                .httpOnly(true)
                .secure(properties.isRefreshCookieSecure())
                .sameSite(properties.getRefreshCookieSameSite())
                .path(COOKIE_PATH)
                .maxAge(refreshTokenTtl)
                .build();
    }

    public ResponseCookie clear() {
        return ResponseCookie.from(properties.getRefreshCookieName(), "")
                .httpOnly(true)
                .secure(properties.isRefreshCookieSecure())
                .sameSite(properties.getRefreshCookieSameSite())
                .path(COOKIE_PATH)
                .maxAge(Duration.ZERO)
                .build();
    }

    public String readRefreshToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (properties.getRefreshCookieName().equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static final class ListOfSupportedSameSite {
        private static boolean contains(String value) {
            return "Strict".equalsIgnoreCase(value)
                    || "Lax".equalsIgnoreCase(value)
                    || "None".equalsIgnoreCase(value);
        }
    }
}
