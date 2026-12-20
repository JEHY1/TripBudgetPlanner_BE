package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/** openapi `ChatMessageCreate`. 대화와 여행 ID는 null을 보낼 수 있지만 빠뜨릴 수는 없다. */
public record ChatMessageRequest(
        JsonNode conversationId,
        JsonNode tripId,
        @NotBlank(message = "질문을 입력해 주세요.")
        @Size(max = ChatMessageRequest.MAX_LENGTH, message = "질문은 500자 이하로 입력해 주세요.")
        String message) {
    public static final int MAX_LENGTH = 500;
}
