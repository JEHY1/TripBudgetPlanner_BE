package com.ssafy.planner.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ssafy.auth")
public class AuthProperties {
    private String refreshCookieName = "refreshToken";
    private boolean refreshCookieSecure = true;
    private String refreshCookieSameSite = "Strict";
    private List<String> allowedOrigins = List.of();
    private List<String> allowedOriginPatterns = List.of();
    private Duration corsMaxAge = Duration.ofHours(1);
    /** 아이디 하나의 로그인 실패 한도(loginWindow 안). */
    private int loginMaxAttempts = 5;
    /** 클라이언트 IP 하나의 로그인 실패 한도. 공유 IP의 다른 사용자를 막지 않게 아이디 한도보다 훨씬 크게 둔다. */
    private int loginIpMaxAttempts = 100;
    /** X-Forwarded-For를 믿을 프록시의 IP 또는 CIDR. 비어 있으면 헤더를 쓰지 않는다. */
    private List<String> trustedProxies = List.of();
    private Duration loginWindow = Duration.ofMinutes(15);

    public String getRefreshCookieName() {
        return refreshCookieName;
    }

    public void setRefreshCookieName(String refreshCookieName) {
        this.refreshCookieName = refreshCookieName;
    }

    public boolean isRefreshCookieSecure() {
        return refreshCookieSecure;
    }

    public void setRefreshCookieSecure(boolean refreshCookieSecure) {
        this.refreshCookieSecure = refreshCookieSecure;
    }

    public String getRefreshCookieSameSite() {
        return refreshCookieSameSite;
    }

    public void setRefreshCookieSameSite(String refreshCookieSameSite) {
        this.refreshCookieSameSite = refreshCookieSameSite;
    }

    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    public void setAllowedOrigins(List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    public List<String> getAllowedOriginPatterns() {
        return allowedOriginPatterns;
    }

    public void setAllowedOriginPatterns(List<String> allowedOriginPatterns) {
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    public Duration getCorsMaxAge() {
        return corsMaxAge;
    }

    public void setCorsMaxAge(Duration corsMaxAge) {
        this.corsMaxAge = corsMaxAge;
    }

    public int getLoginMaxAttempts() {
        return loginMaxAttempts;
    }

    public void setLoginMaxAttempts(int loginMaxAttempts) {
        this.loginMaxAttempts = loginMaxAttempts;
    }

    public int getLoginIpMaxAttempts() {
        return loginIpMaxAttempts;
    }

    public void setLoginIpMaxAttempts(int loginIpMaxAttempts) {
        this.loginIpMaxAttempts = loginIpMaxAttempts;
    }

    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies;
    }

    public Duration getLoginWindow() {
        return loginWindow;
    }

    public void setLoginWindow(Duration loginWindow) {
        this.loginWindow = loginWindow;
    }
}
