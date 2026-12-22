package com.ssafy.planner.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 멱등 지문이 이 JSON이다. 바뀌면 배포 전에 보낸 관광지 담기를 다시 보냈을 때 409가 난다. */
class TripPlaceAddRequestTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void attractionRequestsKeepTheirFingerprint() {
        assertEquals("{\"attractionId\":\"1\"}", roundTrip("{\"attractionId\":\"1\"}"));
        assertEquals("{\"attractionId\":\"1\"}", roundTrip("{\"attractionId\":\"1\",\"performanceId\":null}"));
        assertEquals("{\"attractionId\":null}", roundTrip("{\"attractionId\":null}"));
    }

    @Test
    void performanceRequestsHaveADifferentFingerprint() {
        assertEquals("{\"attractionId\":null,\"performanceId\":\"1\"}", roundTrip("{\"performanceId\":\"1\"}"));
    }

    private String roundTrip(String json) {
        return mapper.writeValueAsString(mapper.readValue(json, TripPlaceAddRequest.class));
    }
}
