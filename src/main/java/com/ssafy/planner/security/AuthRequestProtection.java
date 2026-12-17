package com.ssafy.planner.security;
import com.ssafy.planner.config.AuthProperties;
import com.ssafy.planner.exception.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class AuthRequestProtection {
    private final AuthProperties properties;

    public AuthRequestProtection(AuthProperties properties) {
        this.properties = properties;
    }

    public void requireTrustedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        String refreshRequest = request.getHeader("X-Refresh-Request");
        boolean originAllowed = origin != null
                && properties.getAllowedOrigins().stream().map(String::trim).anyMatch(origin::equals);
        if (!originAllowed || !"1".equals(refreshRequest)) {
            throw ApiException.forbidden(
                    "CSRF_VALIDATION_FAILED",
                    "인증 요청의 출처를 확인할 수 없습니다.");
        }
    }
}
