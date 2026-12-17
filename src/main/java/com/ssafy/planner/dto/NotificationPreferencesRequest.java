package com.ssafy.planner.dto;

import tools.jackson.databind.JsonNode;

/** `PUT /users/me/notification-preferences`. 다섯 boolean은 필수, `timeZone`은 생략 가능. */
public record NotificationPreferencesRequest(
        JsonNode dailyReportInAppEnabled,
        JsonNode budget80Enabled,
        JsonNode budgetExceededEnabled,
        JsonNode dailyTargetExceededEnabled,
        JsonNode webPushEnabled,
        JsonNode timeZone) {
}
