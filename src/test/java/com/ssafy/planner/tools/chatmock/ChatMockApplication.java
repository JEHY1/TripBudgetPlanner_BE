package com.ssafy.planner.tools.chatmock;

import com.ssafy.planner.TripBudgetPlannerApplication;
import com.ssafy.planner.external.ChatMockServer;
import com.ssafy.planner.external.ChatMockServer.KmaRequest;
import com.ssafy.planner.external.ChatMockServer.Response;

import java.net.URI;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * 화면 연동용 로컬 실행. 실제 AI와 기상청 대신 {@link ChatMockServer}를 쓰므로 키가 필요 없다(README "챗봇을 모의 AI로 실행").
 * 질문에 들어간 낱말로 답을 고른다. 로컬 DB가 아니면 실행하지 않는다.
 */
public final class ChatMockApplication {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private ChatMockApplication() {
    }

    public static void main(String[] args) throws Exception {
        // devtools는 main을 한 번 더 실행해 같은 인자를 겹쳐 넣는다(모의 서버 주소가 쉼표로 이어짐).
        System.setProperty("spring.devtools.restart.enabled", "false");
        ChatMockServer server = new ChatMockServer();
        server.ai(ChatMockApplication::reply);
        server.kma(ChatMockApplication::forecast);

        List<String> arguments = new ArrayList<>(Arrays.asList(args));
        arguments.addAll(List.of(
                "--spring.profiles.active=local",
                "--ssafy.local-seed.enabled=true",
                "--ssafy.tourapi.service-key=",
                "--ssafy.chat.ai.base-url=" + server.aiBaseUrl(),
                "--ssafy.chat.ai.api-key=mock",
                "--ssafy.chat.ai.model=mock",
                "--ssafy.kma.service-key=mock",
                "--ssafy.kma.short-term-base-url=" + server.kmaBaseUrl(),
                "--ssafy.kma.mid-term-base-url=" + server.kmaBaseUrl()));
        SpringApplication application = new SpringApplication(TripBudgetPlannerApplication.class);
        application.addInitializers(context -> requireLocalDatabase(
                context.getEnvironment().getRequiredProperty("spring.datasource.url")));
        application.addListeners((ApplicationListener<ApplicationReadyEvent>) event ->
                seedFestivals(event.getApplicationContext().getBean(JdbcTemplate.class)));
        application.run(arguments.toArray(String[]::new));
    }

    private static void requireLocalDatabase(String url) {
        String host = URI.create(url.substring("jdbc:".length())).getHost();
        if (!List.of("localhost", "127.0.0.1").contains(String.valueOf(host))) {
            throw new IllegalStateException("모의 실행은 이 컴퓨터의 DB(localhost)에서만 할 수 있습니다.");
        }
    }

    /** 로컬 시드에 없는 축제 셋: 열리는 중, 예정, 기간을 모름. 날짜는 실행할 때마다 오늘에 맞춘다. */
    private static void seedFestivals(JdbcTemplate jdbcTemplate) {
        LocalDate today = LocalDate.now(SEOUL);
        jdbcTemplate.update("INSERT IGNORE INTO place_types (code, name, sort_order) VALUES ('15', '축제공연행사', 15)");
        festival(jdbcTemplate, "LOCAL-MOCK-FEST-1", "로컬테스트 열리는 축제", today.minusDays(1), today.plusDays(20));
        festival(jdbcTemplate, "LOCAL-MOCK-FEST-2", "로컬테스트 예정 축제", today.plusDays(2), today.plusDays(9));
        festival(jdbcTemplate, "LOCAL-MOCK-FEST-3", "로컬테스트 기간 모름 축제", null, null);
    }

    private static void festival(JdbcTemplate jdbcTemplate, String id, String name, LocalDate start, LocalDate end) {
        jdbcTemplate.update(
                """
                INSERT INTO attractions (external_content_id, external_content_type, region_id, place_type_id, name,
                                         address, event_start_date, event_end_date, synced_at, created_at, updated_at)
                SELECT ?, '15', r.id, t.id, ?, '서울 테스트구 축제로 1', ?, ?, UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP()
                FROM regions r JOIN place_types t ON t.code = '15' WHERE r.code = '1'
                ON DUPLICATE KEY UPDATE event_start_date = VALUES(event_start_date),
                                        event_end_date = VALUES(event_end_date)
                """,
                id, name, start == null ? null : Date.valueOf(start), end == null ? null : Date.valueOf(end));
    }

    // ---- 모의 AI ----

    private static Response reply(JsonNode request) {
        JsonNode messages = request.path("messages");
        JsonNode last = messages.get(messages.size() - 1);
        if (!"tool".equals(last.path("role").asString())) {
            String question = last.path("content").asString("");
            sleep(question.contains("오래") ? 20_000 : 1_000);
            return firstReply(question, request.toString().contains("\\\"selected_trip\\\":null"));
        }
        JsonNode result = ChatMockServer.lastToolResult(request);
        String question = lastQuestion(messages);
        if (result.has("help")) {
            return ChatMockServer.answer(result.path("help").asString());
        }
        if (result.has("days")) {
            StringBuilder text = new StringBuilder(result.path("location").asString() + " 예보입니다.");
            for (JsonNode day : result.path("days")) {
                text.append("\n").append(day.path("date").asString()).append(": ")
                        .append(day.path("summary").asString()).append(", ")
                        .append(day.path("min_celsius").asString()).append("~")
                        .append(day.path("max_celsius").asString()).append("도");
            }
            if (result.has("no_forecast_dates")) {
                text.append("\n그 뒤 날짜는 아직 예보가 없어요.");
            }
            return ChatMockServer.answer(text.toString());
        }
        if (result.has("budget_won")) {
            return ChatMockServer.answer("남은 예산은 " + result.path("remaining_won").asString("정하지 않음") + "원이에요.");
        }
        List<Object> ids = new ArrayList<>();
        for (String field : List.of("places", "festivals", "period_unknown")) {
            result.path(field).forEach(place -> ids.add(place.path("id").asString()));
        }
        if (question.contains("없는 장소")) {
            ids.add(0, "999999999");
        }
        return ids.isEmpty()
                ? ChatMockServer.answer("조건에 맞는 곳을 찾지 못했어요. 다른 지역이나 조건을 알려 주세요.")
                : ChatMockServer.answer("이런 곳은 어떠세요?\n마음에 들면 카드에서 여행에 담아 주세요.",
                        ids.subList(0, Math.min(5, ids.size())).toArray());
    }

    private static Response firstReply(String question, boolean noTrip) {
        if (question.contains("오류")) {
            return new Response(500, "{}");
        }
        if (question.contains("깨진 답")) {
            return ChatMockServer.content("{\"answer\": ");
        }
        if (question.contains("방법") || question.contains("어떻게")) {
            return ChatMockServer.toolCalls("get_app_help", "{\"topic\":\"영수증으로 기록\"}");
        }
        String region = noTrip ? "\"region\":\"서울\"" : "";
        if (question.contains("날씨")) {
            return ChatMockServer.toolCalls("get_weather", "{" + region + "}");
        }
        if (question.contains("예산")) {
            return noTrip ? ChatMockServer.answer("여행을 먼저 골라 주세요.")
                    : ChatMockServer.toolCalls("get_trip_summary", "{}");
        }
        if (question.contains("축제")) {
            return ChatMockServer.toolCalls("search_festivals", "{" + region + "}");
        }
        if (question.contains("추천") || question.contains("장소") || question.contains("곳")) {
            return ChatMockServer.toolCalls("search_places", "{\"region\":\"서울\",\"exclude_previous\":"
                    + question.contains("다른") + "}");
        }
        return ChatMockServer.answer("국내 여행지, 축제, 날씨와 앱 사용법을 물어봐 주세요.");
    }

    private static String lastQuestion(JsonNode messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).path("role").asString())) {
                return messages.get(i).path("content").asString("");
            }
        }
        return "";
    }

    // ---- 모의 기상청 ----

    private static Response forecast(KmaRequest request) {
        Map<String, String> params = request.params();
        if ("getVilageFcst".equals(request.operation())) {
            LocalDate issued = LocalDate.parse(params.get("base_date"), DateTimeFormatter.BASIC_ISO_DATE);
            List<Map<String, String>> items = new ArrayList<>();
            for (int day = 0; day <= 3; day++) {
                for (int hour = 0; hour < 24; hour++) {
                    boolean rain = day == 1 && hour >= 13 && hour <= 17;
                    Map<String, String> values = Map.of("TMP", Integer.toString(5 + Math.min(hour, 23 - hour)),
                            "SKY", rain ? "4" : "1", "POP", rain ? "80" : "10", "PTY", rain ? "1" : "0");
                    String date = DateTimeFormatter.BASIC_ISO_DATE.format(issued.plusDays(day));
                    String time = "%02d00".formatted(hour);
                    values.forEach((category, value) -> items.add(Map.of(
                            "fcstDate", date, "fcstTime", time, "category", category, "fcstValue", value)));
                }
            }
            return ChatMockServer.kmaItems(items);
        }
        Map<String, Object> item = new HashMap<>();
        for (int day = params.get("tmFc").endsWith("1800") ? 5 : 4; day <= 10; day++) {
            for (String half : day < 8 ? List.of("Am", "Pm") : List.of("")) {
                item.put("wf" + day + half, day % 3 == 0 ? "흐리고 비" : "맑음");
                item.put("rnSt" + day + half, day % 3 == 0 ? 70 : 10);
            }
            item.put("taMin" + day, 4);
            item.put("taMax" + day, 13);
        }
        return ChatMockServer.kmaItems(List.of(item));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
