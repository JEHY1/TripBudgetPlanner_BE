package com.ssafy.planner.security;
import com.ssafy.planner.config.CorsPolicy;
import com.ssafy.planner.exception.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class AuthRequestProtection {
    private final CorsPolicy corsPolicy;

    public AuthRequestProtection(CorsPolicy corsPolicy) {
        this.corsPolicy = corsPolicy;
    }

    public void requireTrustedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        String refreshRequest = request.getHeader("X-Refresh-Request");
        // CORS와 같은 허용 목록(정확한 origin + 패턴)으로 판단한다.
        boolean originAllowed = corsPolicy.isAllowedOrigin(origin);
        if (!originAllowed || !"1".equals(refreshRequest)) {
            throw ApiException.forbidden(
                    "CSRF_VALIDATION_FAILED",
                    "인증 요청의 출처를 확인할 수 없습니다.");
        }
    }
}
