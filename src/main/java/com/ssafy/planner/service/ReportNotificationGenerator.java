package com.ssafy.planner.service;

import com.ssafy.planner.dto.ReportSummaryResponse;
import com.ssafy.planner.model.NotificationPreferenceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.NotificationRepository;

import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 23:00 일일 리포트와 같은 트랜잭션에서 인앱 알림을 만든다(FR-RPT-03, FR-RPT-04, 계약 6.2).
 * 사용자가 끈 유형은 만들지 않고, dedupe key가 이미 있으면 건너뛴다.
 * <ul>
 *   <li>DAILY_REPORT: {@code trip:{tripId}:daily-report:{date}}</li>
 *   <li>BUDGET_80_PERCENT: 소진율 80% 이상, BUDGET_EXCEEDED: 사용액이 예산 초과.
 *       {@code trip:{tripId}:budget:v{budgetVersion}:threshold:{80|100}}</li>
 *   <li>DAILY_TARGET_EXCEEDED: 당일 사용액이 리포트의 1일 권장액(당일 포함, 결정 D7) 초과.
 *       {@code trip:{tripId}:daily-target:{date}}</li>
 * </ul>
 * 예산이 미정이거나 0이면 예산 알림을, 권장액이 없으면 권장액 알림을 만들지 않는다(FR-RPT-06).
 * 새로 만든 알림은 트랜잭션 커밋 뒤 웹 푸시로도 보낸다(사용자가 켠 경우, {@link WebPushDispatcher}).
 */
@Component
public class ReportNotificationGenerator {
    private final NotificationRepository repository;
    private final WebPushDispatcher webPushDispatcher;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    ReportNotificationGenerator(
            NotificationRepository repository,
            WebPushDispatcher webPushDispatcher,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.webPushDispatcher = webPushDispatcher;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** 새로 만든 알림 수를 돌려준다. */
    public int createFor(long reportId, TripRecord trip, ReportSummaryResponse summary) {
        NotificationPreferenceRecord preferences =
                repository.findPreferences(trip.userId()).orElse(NotificationPreferenceRecord.DEFAULT);
        LocalDate date = summary.asOf();
        Instant now = clock.instant();
        int created = 0;

        if (preferences.dailyReportInAppEnabled()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reportDate", date.toString());
            payload.put("todaySpentAmount", summary.today().amount());
            payload.put("todayCount", summary.today().count());
            payload.put("spentTotal", summary.spentTotal());
            payload.put("budgetAmount", summary.currentBudget());
            payload.put("dailyRecommendedAmount", summary.dailyRecommendedAmount());
            created += insert(trip, reportId, "DAILY_REPORT",
                    "trip:" + trip.id() + ":daily-report:" + date,
                    date + " 소비 리포트가 도착했어요",
                    "오늘 사용액 " + won(summary.today().amount()) + " · 누적 " + won(summary.spentTotal()),
                    payload, now);
        }

        Long budget = summary.currentBudget();
        if (budget != null && budget > 0) {
            long budgetVersion = repository.budgetVersion(trip.id());
            String prefix = "trip:" + trip.id() + ":budget:v" + budgetVersion + ":threshold:";
            if (preferences.budget80Enabled() && summary.spentTotal() * 10 >= budget * 8) {
                created += insert(trip, reportId, "BUDGET_80_PERCENT", prefix + 80,
                        "여행 예산의 80%를 사용했어요",
                        "현재 사용액 " + won(summary.spentTotal()) + " · 예산 " + won(budget),
                        budgetPayload(summary.spentTotal(), budget, 80), now);
            }
            if (preferences.budgetExceededEnabled() && summary.spentTotal() > budget) {
                created += insert(trip, reportId, "BUDGET_EXCEEDED", prefix + 100,
                        "여행 예산을 초과했어요",
                        "현재 사용액 " + won(summary.spentTotal()) + " · 예산 " + won(budget),
                        budgetPayload(summary.spentTotal(), budget, 100), now);
            }
        }

        Long recommended = summary.dailyRecommendedAmount();
        if (preferences.dailyTargetExceededEnabled() && recommended != null
                && summary.today().amount() > recommended) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("date", date.toString());
            payload.put("spentAmount", summary.today().amount());
            payload.put("recommendedAmount", recommended);
            created += insert(trip, reportId, "DAILY_TARGET_EXCEEDED",
                    "trip:" + trip.id() + ":daily-target:" + date,
                    "오늘 권장 사용액을 넘었어요",
                    "오늘 사용액 " + won(summary.today().amount()) + " · 권장액 " + won(recommended),
                    payload, now);
        }
        return created;
    }

    private int insert(
            TripRecord trip,
            long reportId,
            String type,
            String dedupeKey,
            String title,
            String body,
            Map<String, Object> payload,
            Instant now) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Notification payload could not be serialized.", exception);
        }
        OptionalLong notificationId =
                repository.insertIfAbsent(trip.userId(), trip.id(), reportId, type, dedupeKey, title, body, json, now);
        if (notificationId.isEmpty()) {
            return 0;
        }
        webPushDispatcher.dispatchAfterCommit(notificationId.getAsLong(), trip.userId());
        return 1;
    }

    private static Map<String, Object> budgetPayload(long spent, long budget, int thresholdPercent) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("spentAmount", spent);
        payload.put("budgetAmount", budget);
        payload.put("thresholdPercent", thresholdPercent);
        return payload;
    }

    private static String won(long amount) {
        return NumberFormat.getIntegerInstance(Locale.KOREA).format(amount) + "원";
    }
}
