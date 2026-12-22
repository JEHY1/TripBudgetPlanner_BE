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
 * 인앱 알림을 만든다(FR-RPT-03, FR-RPT-04, 계약 6.2, 결정 D37). DAILY_REPORT는 23:00 일일 리포트와 같은
 * 트랜잭션에서, 나머지는 지출 저장 직후({@link BudgetAlertService}) 만들고 23:00에는 놓친 것만 채운다.
 * 사용자가 끈 유형은 만들지 않고, dedupe key가 이미 있으면 건너뛴다.
 * <ul>
 *   <li>DAILY_REPORT: {@code trip:{tripId}:daily-report:{date}}</li>
 *   <li>BUDGET_80_PERCENT: 소진율 80% 이상, BUDGET_EXCEEDED: 사용액이 예산 초과.
 *       {@code trip:{tripId}:budget:v{budgetVersion}:threshold:{80|100}}</li>
 *   <li>DAILY_TARGET_EXCEEDED: 당일 사용액이 그날 지출 전 권장액 초과(결정 D40,
 *       {@link ReportCalculator#dailyTarget}). 리포트의 {@code dailyRecommendedAmount}와 다른 값이다.
 *       {@code trip:{tripId}:daily-target:{date}}</li>
 * </ul>
 * 예산을 넘었으면 80% 알림 대신 초과 알림 하나만 만들고, 같은 예산 버전에서 초과를 알린 뒤에는 80%를 알리지 않는다
 * (초과 알림을 끈 사용자에게는 80% 알림을 만든다). 권장액 알림은 기준일이 여행 기간 안일 때만 만든다.
 * 예산이 미정이거나 0이면 예산 알림을, 권장액이 없거나 0원이면 권장액 알림을 만들지 않는다(FR-RPT-06, D40).
 * 새로 만든 알림은 트랜잭션 커밋 뒤 웹 푸시로도 보낸다(사용자가 켠 경우, {@link WebPushDispatcher}).
 */
@Component
public class ReportNotificationGenerator {
    private final NotificationRepository repository;
    private final ReportCalculator calculator;
    private final WebPushDispatcher webPushDispatcher;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    ReportNotificationGenerator(
            NotificationRepository repository,
            ReportCalculator calculator,
            WebPushDispatcher webPushDispatcher,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.calculator = calculator;
        this.webPushDispatcher = webPushDispatcher;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** 23:00 리포트의 알림. 지출 저장 직후 놓친 예산·권장액 알림도 만든다. 새로 만든 알림 수를 돌려준다. */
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

        return created + createThresholdAlerts(reportId, trip, summary, true);
    }

    /**
     * 예산·권장액 알림만 만든다. 여행 행을 잠근 트랜잭션 안에서 부른다. 새로 만든 알림 수를 돌려준다.
     *
     * @param reportId 23:00 리포트에서 만들 때만 있고, 지출 저장 직후에는 null
     * @param checkDailyTarget 오늘 권장액도 판정할지
     */
    int createThresholdAlerts(Long reportId, TripRecord trip, ReportSummaryResponse summary, boolean checkDailyTarget) {
        NotificationPreferenceRecord preferences =
                repository.findPreferences(trip.userId()).orElse(NotificationPreferenceRecord.DEFAULT);
        LocalDate date = summary.asOf();
        Instant now = clock.instant();
        int created = 0;

        Long budget = summary.currentBudget();
        if (budget != null && budget > 0) {
            long budgetVersion = repository.budgetVersion(trip.id());
            String prefix = "trip:" + trip.id() + ":budget:v" + budgetVersion + ":threshold:";
            if (preferences.budgetExceededEnabled() && summary.spentTotal() > budget) {
                created += insert(trip, reportId, "BUDGET_EXCEEDED", prefix + 100,
                        "여행 예산을 초과했어요",
                        "현재 사용액 " + won(summary.spentTotal()) + " · 예산 " + won(budget),
                        budgetPayload(summary.spentTotal(), budget, 100), now);
            } else if (preferences.budget80Enabled() && summary.spentTotal() * 10 >= budget * 8
                    && !repository.existsByDedupeKey(trip.userId(), prefix + 100)) {
                created += insert(trip, reportId, "BUDGET_80_PERCENT", prefix + 80,
                        "여행 예산의 80%를 사용했어요",
                        "현재 사용액 " + won(summary.spentTotal()) + " · 예산 " + won(budget),
                        budgetPayload(summary.spentTotal(), budget, 80), now);
            }
        }

        boolean duringTrip = !date.isBefore(trip.startDate()) && !date.isAfter(trip.endDate());
        Long recommended = checkDailyTarget && duringTrip && preferences.dailyTargetExceededEnabled()
                ? calculator.dailyTarget(trip, date)
                : null;
        if (recommended != null && recommended > 0 && summary.today().amount() > recommended) {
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
            Long reportId,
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
