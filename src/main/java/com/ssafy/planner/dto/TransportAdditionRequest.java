package com.ssafy.planner.dto;

import com.ssafy.planner.model.TransportMode;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** `POST /trips/{tripId}/budget/transport-additions` 요청. 금액은 인원을 곱한 값이다. */
public record TransportAdditionRequest(
        @NotNull(message = "더할 교통비가 필요합니다.")
        @Size(min = 1, max = 4, message = "교통비는 1~4건을 한 번에 더할 수 있습니다.")
        List<@NotNull(message = "값이 필요합니다.") @Valid Item> items) {
    public enum Source {
        /** 공식 기준 운임을 고치지 않고 쓴 금액. */
        STANDARD_FARE,
        /** 사용자가 직접 넣거나 고친 금액. */
        MANUAL
    }

    public record Item(
            @NotNull(message = "교통수단이 필요합니다.") TransportMode mode,
            @NotNull(message = "금액의 출처가 필요합니다.") Source source,
            @NotNull(message = "금액이 필요합니다.") JsonNode amount) {
    }
}
