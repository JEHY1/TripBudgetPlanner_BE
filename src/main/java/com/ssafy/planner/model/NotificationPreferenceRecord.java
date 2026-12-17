package com.ssafy.planner.model;

public record NotificationPreferenceRecord(
        boolean dailyReportInAppEnabled,
        boolean budget80Enabled,
        boolean budgetExceededEnabled,
        boolean dailyTargetExceededEnabled,
        boolean webPushEnabled,
        String timeZone) {
    public static final NotificationPreferenceRecord DEFAULT =
            new NotificationPreferenceRecord(true, true, true, true, false, "Asia/Seoul");
}
