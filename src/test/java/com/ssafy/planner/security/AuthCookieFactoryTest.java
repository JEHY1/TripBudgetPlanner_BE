package com.ssafy.planner.security;
import com.ssafy.planner.config.AuthProperties;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AuthCookieFactoryTest {
    @Test
    void issuesHttpOnlySecureSameSiteCookieAndExpiresItOnClear() {
        AuthProperties properties = new AuthProperties();
        AuthCookieFactory cookieFactory = new AuthCookieFactory(properties, 60);

        String issued = cookieFactory.issue("opaque-refresh-token").toString();
        String cleared = cookieFactory.clear().toString();

        assertTrue(issued.contains("HttpOnly"));
        assertTrue(issued.contains("Secure"));
        assertTrue(issued.contains("SameSite=Strict"));
        assertTrue(issued.contains("Path=/api/v1/auth"));
        assertTrue(cleared.contains("Max-Age=0"));
        assertTrue(cleared.contains("HttpOnly"));
    }
}
