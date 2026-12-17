package com.ssafy.planner.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

class ProblemResponseTest {
    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void omitsExtensionFieldsWhenAbsent() {
        JsonNode json = objectMapper.valueToTree(ProblemResponse.of(404, "Not found", "d", "/x", "RESOURCE_NOT_FOUND"));

        assertFalse(json.has("errors"));
        assertFalse(json.has("expenseId"));
        assertFalse(json.has("resourceId"));
        assertFalse(json.has("resourceLocation"));
        assertTrue(json.hasNonNull("traceId"));
    }

    @Test
    void idempotencyResultExpiredCarriesResourceReference() {
        ApiException exception = ApiException.idempotencyResultExpired("12", "/api/v1/trips/12");
        JsonNode json = objectMapper.valueToTree(ProblemResponse.of(
                409, exception.title(), exception.getMessage(), "/api/v1/trips", exception.code(),
                exception.extensions()));

        assertEquals("IDEMPOTENCY_RESULT_EXPIRED", json.get("code").asString());
        assertEquals("12", json.get("resourceId").asString());
        assertEquals("/api/v1/trips/12", json.get("resourceLocation").asString());
        assertFalse(json.has("expenseId"));
    }

    @Test
    void receiptAlreadyConfirmedCarriesExpenseId() {
        ApiException exception = ApiException.receiptAlreadyConfirmed("301");

        assertEquals(409, exception.status().value());
        assertEquals("301", exception.extensions().expenseId());
    }

    @Test
    void constraintNamesBecomeUpperSnakeCodes() {
        assertEquals("NOT_BLANK", ApiExceptionHandler.constraintCode("NotBlank"));
        assertEquals("SIZE", ApiExceptionHandler.constraintCode("Size"));
        assertEquals("INVALID", ApiExceptionHandler.constraintCode(null));
    }
}
