package com.ssafy.planner.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** 배포처럼 환경변수로 FE origin을 준 상태에서 preflight 허용/거부와 노출 헤더를 확인한다. */
@SpringBootTest(properties = {
        "ssafy.auth.allowed-origins=https://app.example.com",
        "ssafy.auth.allowed-origin-patterns=https://*.preview.example.com",
        "ssafy.auth.cors-max-age=PT30M"
})
@AutoConfigureMockMvc
class CorsIntegrationTest {
    private static final String APP = "https://app.example.com";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void preflightFromConfiguredOriginIsAllowed() throws Exception {
        mockMvc.perform(options("/api/v1/trips/1/expenses/2")
                        .header(HttpHeaders.ORIGIN, APP)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PATCH")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS,
                                "authorization,content-type,if-match,idempotency-key"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, Matchers.allOf(
                        Matchers.containsString("GET"),
                        Matchers.containsString("POST"),
                        Matchers.containsString("PUT"),
                        Matchers.containsString("PATCH"),
                        Matchers.containsString("DELETE"),
                        Matchers.containsString("OPTIONS"))))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, Matchers.allOf(
                        Matchers.containsStringIgnoringCase("authorization"),
                        Matchers.containsStringIgnoringCase("content-type"),
                        Matchers.containsStringIgnoringCase("if-match"),
                        Matchers.containsStringIgnoringCase("idempotency-key"))))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "1800"));
    }

    @Test
    void preflightFromSubdomainPatternIsAllowed() throws Exception {
        String preview = "https://pr-7.preview.example.com";
        mockMvc.perform(options("/api/v1/trips")
                        .header(HttpHeaders.ORIGIN, preview)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, preview))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
    }

    @Test
    void preflightFromUnknownOriginIsRejected() throws Exception {
        for (String origin : new String[] {
                "https://evil.example", "http://app.example.com", "https://app.example.com.evil.io",
                "http://localhost:5173"}) {
            mockMvc.perform(options("/api/v1/trips")
                            .header(HttpHeaders.ORIGIN, origin)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        }
    }

    @Test
    void preflightWithUnlistedMethodOrHeaderIsRejected() throws Exception {
        mockMvc.perform(options("/api/v1/trips")
                        .header(HttpHeaders.ORIGIN, APP)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "TRACE"))
                .andExpect(status().isForbidden());
        mockMvc.perform(options("/api/v1/trips")
                        .header(HttpHeaders.ORIGIN, APP)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-not-allowed"))
                .andExpect(status().isForbidden());
    }

    @Test
    void actualResponseExposesHeadersFeReadsOnce() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/regions").header(HttpHeaders.ORIGIN, APP))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, Matchers.allOf(
                        Matchers.containsString("ETag"),
                        Matchers.containsString("Location"),
                        Matchers.containsString("Retry-After"),
                        Matchers.containsString("Idempotency-Replayed"))))
                .andExpect(header().stringValues(HttpHeaders.VARY, Matchers.hasItem(Matchers.containsString("Origin"))))
                .andReturn();
        // Security와 MVC가 CORS를 이중으로 처리하면 Allow-Origin이 두 번 붙는다.
        assertThat(result.getResponse().getHeaders(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).hasSize(1);
        assertThat(result.getResponse().getHeaders(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS)).hasSize(1);
    }

    @Test
    void actualRequestFromUnknownOriginIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/regions").header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void corsIsManagedOnlyBySecurity() {
        CapturingCorsRegistry registry = new CapturingCorsRegistry();
        context.getBeansOfType(WebMvcConfigurer.class).values().forEach(configurer -> configurer.addCorsMappings(registry));
        assertThat(registry.mappings()).as("WebMvcConfigurer#addCorsMappings").isEmpty();

        assertThat(handlerMapping.getHandlerMethods().values())
                .as("@CrossOrigin")
                .noneMatch(method -> AnnotatedElementUtils.hasAnnotation(method.getMethod(), CrossOrigin.class)
                        || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), CrossOrigin.class));
    }

    private static final class CapturingCorsRegistry extends CorsRegistry {
        Map<String, CorsConfiguration> mappings() {
            return getCorsConfigurations();
        }
    }
}
