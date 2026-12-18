package com.ssafy.planner.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** 컨테이너 헬스체크에 필요한 것만 인증 없이 열려 있는지 확인한다(결정 D30). */
@SpringBootTest
@AutoConfigureMockMvc
class ActuatorExposureIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthShowsStatusWithoutDetails() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/actuator", "/actuator/health/db", "/actuator/env", "/actuator/metrics", "/actuator/info",
        "/actuator/heapdump", "/actuator/loggers"
    })
    void otherActuatorPathsStayClosed(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
    }
}
