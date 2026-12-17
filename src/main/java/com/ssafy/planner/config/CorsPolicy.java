package com.ssafy.planner.config;

import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;

/**
 * 브라우저 CORS 정책을 한 곳에서 만든다. Spring Security CORS 필터와 refresh/logout 출처 검증이 같은 정책을 쓴다.
 * Spring MVC 쪽 CORS(WebMvcConfigurer#addCorsMappings, @CrossOrigin)는 쓰지 않는다.
 *
 * <p>허용 origin은 AUTH_ALLOWED_ORIGINS(정확한 origin, 쉼표 구분)와 AUTH_ALLOWED_ORIGIN_PATTERNS(하위 도메인 패턴)로만 받는다.
 * credential 요청을 허용하므로 모든 origin을 뜻하는 와일드카드는 기동 시 거부한다. 둘 다 비어 있으면 교차 출처 요청을 모두
 * 거부하는 안전한 상태로 기동하고 경고만 남긴다.
 */
@Component
public class CorsPolicy {
    public static final List<String> ALLOWED_METHODS =
            List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    public static final List<String> ALLOWED_HEADERS = List.of(
            HttpHeaders.AUTHORIZATION,
            HttpHeaders.CONTENT_TYPE,
            HttpHeaders.IF_MATCH,
            "Idempotency-Key",
            "X-Refresh-Request");
    /** FE가 응답에서 읽는 헤더(openapi.yaml 기준). Cache-Control·Content-Type 등 CORS 기본 노출 헤더는 넣지 않는다. */
    public static final List<String> EXPOSED_HEADERS = List.of(
            HttpHeaders.ETAG,
            HttpHeaders.LOCATION,
            HttpHeaders.RETRY_AFTER,
            "Idempotency-Replayed");

    private static final Logger log = LoggerFactory.getLogger(CorsPolicy.class);
    private static final Pattern EXACT_ORIGIN = Pattern.compile("^https?://[^/?#*\\s]+$");
    private static final Pattern ORIGIN_PATTERN = Pattern.compile("^https?://[^/?#\\s]+$");

    private final CorsConfiguration configuration;

    public CorsPolicy(AuthProperties properties) {
        this.configuration = build(properties);
        if (configuration.getAllowedOrigins().isEmpty() && configuration.getAllowedOriginPatterns().isEmpty()) {
            log.warn("CORS 허용 origin이 비어 있습니다. 교차 출처 브라우저 요청과 쿠키 refresh/logout이 모두 거부됩니다. "
                    + "배포 FE origin을 AUTH_ALLOWED_ORIGINS(쉼표 구분)에 설정하세요.");
        } else {
            log.info("CORS 허용 origin={}, patterns={}",
                    configuration.getAllowedOrigins(), configuration.getAllowedOriginPatterns());
        }
    }

    public CorsConfiguration configuration() {
        return configuration;
    }

    /** 브라우저가 보낸 Origin이 CORS 허용 목록과 일치하는지 확인한다. */
    public boolean isAllowedOrigin(String origin) {
        return origin != null && configuration.checkOrigin(origin) != null;
    }

    static CorsConfiguration build(AuthProperties properties) {
        List<String> origins = normalize(properties.getAllowedOrigins());
        List<String> patterns = normalize(properties.getAllowedOriginPatterns());
        for (String origin : origins) {
            if (origin.contains("*")) {
                throw new IllegalStateException("AUTH_ALLOWED_ORIGINS에는 와일드카드를 쓸 수 없습니다(credential CORS). "
                        + "하위 도메인 허용이 필요하면 AUTH_ALLOWED_ORIGIN_PATTERNS를 쓰세요: " + origin);
            }
            if (!EXACT_ORIGIN.matcher(origin).matches()) {
                throw new IllegalStateException(
                        "AUTH_ALLOWED_ORIGINS 값은 scheme://host[:port] 형식이어야 합니다(경로 없음): " + origin);
            }
        }
        for (String pattern : patterns) {
            if (!ORIGIN_PATTERN.matcher(pattern).matches()) {
                throw new IllegalStateException(
                        "AUTH_ALLOWED_ORIGIN_PATTERNS 값은 scheme://host[:port] 형식이어야 합니다: " + pattern);
            }
            String host = pattern.substring(pattern.indexOf("://") + 3).replaceFirst(":[^:]*$", "");
            // "*", "*.com"처럼 사실상 모든 호스트(또는 TLD 전체)를 여는 패턴은 막는다. "*.example.com"은 허용
            boolean tooBroad = host.startsWith("*")
                    && (!host.startsWith("*.") || !host.substring(2).contains("."));
            if (tooBroad) {
                throw new IllegalStateException("AUTH_ALLOWED_ORIGIN_PATTERNS에 모든 호스트를 허용하는 패턴은 쓸 수 없습니다"
                        + "(credential CORS): " + pattern);
            }
        }

        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedOriginPatterns(patterns);
        cors.setAllowCredentials(true);
        cors.setAllowedMethods(ALLOWED_METHODS);
        cors.setAllowedHeaders(ALLOWED_HEADERS);
        cors.setExposedHeaders(EXPOSED_HEADERS);
        cors.setMaxAge(properties.getCorsMaxAge());
        return cors;
    }

    private static List<String> normalize(List<String> values) {
        return values.stream()
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(value -> value.endsWith("/") ? value.substring(0, value.length() - 1) : value)
                .distinct()
                .toList();
    }
}
