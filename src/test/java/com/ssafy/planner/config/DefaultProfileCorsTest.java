package com.ssafy.planner.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

/** 기본(운영 기준) 프로필은 허용 origin 기본값이 없어 교차 출처 요청을 거부하고 local 시드도 켜지 않는다. */
@SpringBootTest
@AutoConfigureMockMvc
class DefaultProfileCorsTest {
    @Autowired
    private Environment environment;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private CorsPolicy corsPolicy;

    @Test
    void noOriginIsAllowedWithoutConfiguration() throws Exception {
        assumeTrue(environment.getProperty("AUTH_ALLOWED_ORIGINS") == null, "AUTH_ALLOWED_ORIGINS overridden");
        assumeTrue(environment.getProperty("AUTH_ALLOWED_ORIGIN_PATTERNS") == null,
                "AUTH_ALLOWED_ORIGIN_PATTERNS overridden");
        assertThat(corsPolicy.configuration().getAllowedOrigins()).isEmpty();
        assertThat(corsPolicy.configuration().getAllowedOriginPatterns()).isEmpty();
        for (String origin : new String[] {"http://localhost:5173", "http://127.0.0.1:5173"}) {
            mockMvc.perform(options("/api/v1/trips")
                            .header(HttpHeaders.ORIGIN, origin)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        }
    }

    @Test
    void localSeedLoaderIsNotRegistered() {
        assertThat(context.getBeansOfType(LocalSeedDataLoader.class)).isEmpty();
    }
}
