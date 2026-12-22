package com.ssafy.planner.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

/**
 * 관광지나 공연 하나를 담는다. 어느 쪽을 보냈는지는 서비스가 확인한다.
 *
 * <p>멱등 지문은 이 객체의 JSON이다. 공연 ID가 없으면 JSON에서 빠져야 공연 기능 전에 보낸 관광지 요청
 * {@code {"attractionId":"1"}}의 지문이 그대로다.
 */
public record TripPlaceAddRequest(
        JsonNode attractionId, @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode performanceId) {
    public TripPlaceAddRequest {
        // null로 보낸 것은 보내지 않은 것과 같다
        performanceId = performanceId != null && performanceId.isNull() ? null : performanceId;
    }
}
