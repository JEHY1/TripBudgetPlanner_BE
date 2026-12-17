package com.ssafy.planner.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;

class CorsPolicyTest {
    private static AuthProperties properties(List<String> origins, List<String> patterns) {
        AuthProperties properties = new AuthProperties();
        properties.setAllowedOrigins(origins);
        properties.setAllowedOriginPatterns(patterns);
        return properties;
    }

    @Test
    void buildsCredentialedPolicyFromExplicitOrigins() {
        CorsPolicy policy = new CorsPolicy(properties(
                List.of(" https://app.example.com/ ", "https://app.example.com", ""), List.of()));
        CorsConfiguration cors = policy.configuration();

        assertThat(cors.getAllowedOrigins()).containsExactly("https://app.example.com");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.getAllowedMethods())
                .containsExactlyInAnyOrder("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
        assertThat(cors.getAllowedHeaders())
                .contains("Authorization", "Content-Type", "If-Match", "Idempotency-Key", "X-Refresh-Request");
        assertThat(cors.getExposedHeaders())
                .contains("ETag", "Location", "Retry-After", "Idempotency-Replayed");
        assertThat(cors.getMaxAge()).isEqualTo(Duration.ofHours(1).toSeconds());
        assertThat(policy.isAllowedOrigin("https://app.example.com")).isTrue();
        assertThat(policy.isAllowedOrigin("https://evil.example.com")).isFalse();
        assertThat(policy.isAllowedOrigin(null)).isFalse();
    }

    @Test
    void emptyConfigurationAllowsNoOrigin() {
        CorsPolicy policy = new CorsPolicy(properties(List.of(), List.of()));

        assertThat(policy.configuration().getAllowedOrigins()).isEmpty();
        assertThat(policy.isAllowedOrigin("http://localhost:5173")).isFalse();
    }

    @Test
    void subdomainPatternMatchesOnlyThatDomain() {
        CorsPolicy policy = new CorsPolicy(properties(List.of(), List.of("https://*.preview.example.com")));

        assertThat(policy.isAllowedOrigin("https://pr-12.preview.example.com")).isTrue();
        assertThat(policy.isAllowedOrigin("https://preview.example.com.evil.io")).isFalse();
        assertThat(policy.isAllowedOrigin("http://pr-12.preview.example.com")).isFalse();
    }

    @Test
    void rejectsWildcardOrigins() {
        assertThatThrownBy(() -> new CorsPolicy(properties(List.of("*"), List.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUTH_ALLOWED_ORIGINS");
        assertThatThrownBy(() -> new CorsPolicy(properties(List.of("https://*.example.com"), List.of())))
                .isInstanceOf(IllegalStateException.class);
        for (String pattern : List.of("*", "https://*", "https://*:443", "https://*.com", "https://*example.com")) {
            assertThatThrownBy(() -> new CorsPolicy(properties(List.of(), List.of(pattern))))
                    .as(pattern)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void rejectsMalformedOrigins() {
        for (String origin : List.of("app.example.com", "https://app.example.com/path", "ftp://app.example.com")) {
            assertThatThrownBy(() -> new CorsPolicy(properties(List.of(origin), List.of())))
                    .as(origin)
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
