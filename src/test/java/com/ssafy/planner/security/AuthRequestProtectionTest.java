package com.ssafy.planner.security;
import com.ssafy.planner.config.AuthProperties;
import com.ssafy.planner.config.CorsPolicy;
import com.ssafy.planner.exception.ApiException;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthRequestProtectionTest {
    @Test
    void requiresAnAllowedOriginAndRefreshMarker() {
        AuthProperties properties = new AuthProperties();
        properties.setAllowedOrigins(List.of("https://app.example"));
        AuthRequestProtection protection = new AuthRequestProtection(new CorsPolicy(properties));

        MockHttpServletRequest validRequest = new MockHttpServletRequest();
        validRequest.addHeader("Origin", "https://app.example");
        validRequest.addHeader("X-Refresh-Request", "1");
        assertDoesNotThrow(() -> protection.requireTrustedOrigin(validRequest));

        MockHttpServletRequest forgedRequest = new MockHttpServletRequest();
        forgedRequest.addHeader("Origin", "https://attacker.example");
        forgedRequest.addHeader("X-Refresh-Request", "1");
        assertThrows(ApiException.class, () -> protection.requireTrustedOrigin(forgedRequest));

        MockHttpServletRequest missingMarker = new MockHttpServletRequest();
        missingMarker.addHeader("Origin", "https://app.example");
        assertThrows(ApiException.class, () -> protection.requireTrustedOrigin(missingMarker));
    }
}
