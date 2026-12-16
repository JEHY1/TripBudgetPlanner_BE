package com.ssafy.planner.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
class AuthRequestProtection {
    private final AuthProperties properties;

    AuthRequestProtection(AuthProperties properties) {
        this.properties = properties;
    }

    void requireTrustedOrigin(HttpServletRequest request) {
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
