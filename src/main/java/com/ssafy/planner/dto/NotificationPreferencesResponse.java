package com.ssafy.planner.dto;

/** openapi `NotificationPreferences` 응답. `timeZone`은 항상 Asia/Seoul. */
public record NotificationPreferencesResponse(
        boolean dailyReportInAppEnabled,
        boolean budget80Enabled,
        boolean budgetExceededEnabled,
        boolean dailyTargetExceededEnabled,
        boolean webPushEnabled,
        String timeZone) {
}
