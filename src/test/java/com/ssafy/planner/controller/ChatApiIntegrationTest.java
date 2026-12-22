package com.ssafy.planner.controller;

import static com.ssafy.planner.external.ChatMockServer.answer;
import static com.ssafy.planner.external.ChatMockServer.content;
import static com.ssafy.planner.external.ChatMockServer.kmaItems;
import static com.ssafy.planner.external.ChatMockServer.kmaNoData;
import static com.ssafy.planner.external.ChatMockServer.lastToolResult;
import static com.ssafy.planner.external.ChatMockServer.toolCalls;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.external.ChatMockServer;
import com.ssafy.planner.external.ChatMockServer.KmaRequest;
import com.ssafy.planner.external.ChatMockServer.Response;
import com.ssafy.planner.repository.AccountWithdrawalRepository;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.service.ChatRetentionService;
import com.ssafy.planner.service.ChatTurnStore;
import com.ssafy.planner.service.ChatWeatherService;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 여행 도우미 챗봇(결정 D42). AI와 기상청은 목 서버다. */
@ExtendWith(OutputCaptureExtension.class)
class ChatApiIntegrationTest extends ApiIntegrationTestSupport {
    private static final ChatMockServer SERVER = startServer();
    private static final String API_KEY = "it-ai-key";
    private static final String KMA_KEY = "it-kma-key";
    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private ChatTurnStore turnStore;

    @Autowired
    private ChatRepository chatRepository;

    @Autowired
    private ChatRetentionService retentionService;

    @Autowired
    private ChatWeatherService weatherService;

    @Autowired
    private AccountWithdrawalRepository withdrawalRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** 이 테스트가 만든 장소만 찾게 하는 검색어. */
    private String prefix;
    private long jeju;

    private static ChatMockServer startServer() {
        try {
            return new ChatMockServer();
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ssafy.chat.ai.base-url", SERVER::aiBaseUrl);
        registry.add("ssafy.chat.ai.api-key", () -> API_KEY);
        registry.add("ssafy.chat.ai.model", () -> "it-model");
        registry.add("ssafy.chat.ai.call-timeout", () -> "PT2S");
        // compose가 빈 값을 넘긴 상황. 그래도 none을 보내야 목 서버가 받는다.
        registry.add("OPENAI_REASONING_EFFORT", () -> "");
        registry.add("ssafy.chat.max-concurrent", () -> "2");
        registry.add("ssafy.chat.concurrency-wait", () -> "PT0.2S");
        registry.add("ssafy.kma.short-term-base-url", SERVER::kmaBaseUrl);
        registry.add("ssafy.kma.mid-term-base-url", SERVER::kmaBaseUrl);
        registry.add("ssafy.kma.service-key", () -> KMA_KEY);
    }

    @BeforeEach
    void prepare() {
        SERVER.reset();
        ReflectionTestUtils.invokeMethod(weatherService, "clearCache");
        prefix = "챗" + UUID.randomUUID().toString().substring(0, 8);
        jeju = jdbcTemplate.queryForObject("SELECT id FROM regions WHERE code = '39'", Long.class);
        resetServiceCount(0);
    }

    @AfterEach
    void deletePlaces() {
        resetServiceCount(0);
        jdbcTemplate.update("DELETE FROM attractions WHERE external_content_id LIKE ?", prefix + "%");
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    // ---- 답변과 카드 ----

    @Test
    void recommendsVerifiedPlacesAndStoresTheConversation() throws Exception {
        long tripId = trip(today().plusDays(1), today().plusDays(3));
        long place = place("미술관", "14");
        SERVER.ai(request -> {
            // 외부를 부르는 동안 DB 연결을 잡고 있지 않아야 한다.
            assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections());
            return SERVER.aiRequests().size() == 1
                    ? toolCalls("search_places", "{\"keyword\":\"" + prefix + "\",\"indoor\":true}")
                    : answer("**실내**로는 [미술관](https://evil.example/x)이 좋아요. https://evil.example", place);
        });

        JsonNode body = json(ask(bearer, null, tripId, "비 오는 날 갈 곳 추천해 줘").andExpect(status().isOk())
                .andExpect(header().doesNotExist("Idempotency-Replayed")));

        assertEquals("실내로는 미술관이 좋아요.", body.at("/message/answer").asString());
        JsonNode card = body.at("/message/places/0");
        assertEquals(Long.toString(place), card.path("attractionId").asString());
        assertEquals(prefix + "미술관", card.path("name").asString());
        assertEquals("제주특별자치도", card.path("regionName").asString());
        assertEquals("이유", card.path("reason").asString());
        assertTrue(card.path("eventStatus").isNull());
        assertEquals("KTO_TOURAPI", body.at("/message/sources/0/code").asString());
        assertEquals("관광정보 출처: 한국관광공사(TourAPI)", body.at("/message/sources/0/label").asString());
        assertTrue(body.at("/message/sources/0/issuedAt").isNull());
        assertEquals(0, body.at("/message/notices").size());
        assertEquals(29, body.at("/usage/remaining").asInt());
        assertEquals(Long.toString(tripId), body.at("/conversation/tripId").asString());
        assertEquals("비 오는 날 갈 곳 추천해 줘", body.at("/conversation/title").asString());
        assertEquals(Duration.ofDays(30), Duration.between(
                Instant.parse(body.at("/conversation/lastMessageAt").asString()),
                Instant.parse(body.at("/conversation/expiresAt").asString())));

        // 요청 형태: 키와 모델은 설정값, 저장 안 함, 도구 결과는 tool 역할.
        assertEquals("Bearer " + API_KEY, SERVER.authorizations().get(0));
        JsonNode first = SERVER.aiRequests().get(0);
        assertEquals("it-model", first.path("model").asString());
        assertFalse(first.path("store").asBoolean(true));
        assertEquals("json_schema", first.at("/response_format/type").asString());
        JsonNode second = SERVER.aiRequests().get(1);
        assertEquals("tool", second.path("messages").get(second.path("messages").size() - 1).path("role").asString());

        String conversationId = body.at("/conversation/id").asString();
        mockMvc.perform(get("/api/v1/chat/conversations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(conversationId))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
        // 추천한 뒤 비활성화된 장소는 지난 답변의 카드에서도 사라진다.
        jdbcTemplate.update("UPDATE attractions SET is_active = FALSE WHERE id = ?", place);
        mockMvc.perform(get("/api/v1/chat/conversations/" + conversationId + "/messages")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].question").value("비 오는 날 갈 곳 추천해 줘"))
                .andExpect(jsonPath("$.items[0].places").isEmpty());
    }

    @Test
    void removesPlacesThatWereNotLookedUpOrAreInactive() throws Exception {
        long shown = place("보인곳", "12");
        long neverShown = place("안보인곳", "12");
        long closed = place("닫은곳", "12");
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() == 1) {
                return toolCalls("search_places", "{\"keyword\":\"" + prefix + "보인곳\"}",
                        "search_places", "{\"keyword\":\"" + prefix + "닫은곳\"}");
            }
            jdbcTemplate.update("UPDATE attractions SET is_active = FALSE WHERE id = ?", closed);
            return answer("추천합니다.", neverShown, shown, closed, "999999999999", "abc", shown);
        });

        ask(bearer, null, null, "추천해 줘").andExpect(status().isOk())
                .andExpect(jsonPath("$.message.places.length()").value(1))
                .andExpect(jsonPath("$.message.places[0].attractionId").value(Long.toString(shown)))
                .andExpect(jsonPath("$.message.notices[0]").value("PLACES_REMOVED"));
    }

    @Test
    void recommendsOnlyFestivalsOverlappingTheTrip() throws Exception {
        LocalDate start = today().plusDays(10);
        long tripId = trip(start, start.plusDays(2));
        long ended = festival("끝난축제", today().minusDays(10), today().minusDays(1));
        long before = festival("여행전축제", today(), start.minusDays(1));
        long overlapping = festival("겹친축제", start.minusDays(5), start);
        long after = festival("여행후축제", start.plusDays(3), start.plusDays(9));
        long unknown = festival("모름축제", null, null);
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> switch (SERVER.aiRequests().size()) {
            case 1 -> toolCalls("search_festivals",
                    "{\"keyword\":\"" + prefix + "\",\"start_date\":\"2000-01-01\",\"end_date\":\"2999-12-31\"}");
            case 2 -> {
                results.add(lastToolResult(request));
                yield toolCalls("search_places", "{\"keyword\":\"" + prefix + "\"}");
            }
            default -> {
                results.add(lastToolResult(request));
                yield answer("축제입니다.", ended, before, overlapping, after, unknown);
            }
        });

        ask(bearer, null, tripId, "축제 있어?").andExpect(status().isOk())
                .andExpect(jsonPath("$.message.places.length()").value(2))
                .andExpect(jsonPath("$.message.places[0].attractionId").value(Long.toString(overlapping)))
                .andExpect(jsonPath("$.message.places[0].eventStatus").value("UPCOMING"))
                .andExpect(jsonPath("$.message.places[1].attractionId").value(Long.toString(unknown)))
                .andExpect(jsonPath("$.message.places[1].eventStatus").value("UNKNOWN"))
                .andExpect(jsonPath("$.message.notices[0]").value("EVENT_PERIOD_UNKNOWN"));
        assertEquals(1, results.get(0).path("festivals").size());
        assertEquals(1, results.get(0).path("period_unknown").size());
        assertEquals(0, results.get(1).path("places").size(), "장소 검색에는 축제가 나오지 않는다");
    }

    /** 앞 대화에서 추천한 축제라도 지금 고른 여행 기간에 맞지 않으면 카드로 나가지 않는다. */
    @Test
    void checksPreviouslyRecommendedFestivalsAgainstTheCurrentTrip() throws Exception {
        long festival = festival("지금축제", today().minusDays(1), today().plusDays(1));
        SERVER.aiReplies(toolCalls("search_festivals", "{\"keyword\":\"" + prefix + "\"}"), answer("있어요.", festival));
        long tripId = trip(today(), today().plusDays(1));
        String conversationId = json(ask(bearer, null, tripId, "축제 알려 줘")
                .andExpect(jsonPath("$.message.places[0].eventStatus").value("ONGOING")))
                .at("/conversation/id").asString();
        // 대화의 여행은 그대로이고 일정만 바뀌었다.
        jdbcTemplate.update("UPDATE trips SET start_date = ?, end_date = ? WHERE id = ?",
                Date.valueOf(today().plusDays(30)), Date.valueOf(today().plusDays(31)), tripId);
        SERVER.aiReplies(answer("아까 그 축제요.", festival));

        ask(bearer, conversationId, tripId, "아까 그 축제 갈 수 있어?").andExpect(status().isOk())
                .andExpect(jsonPath("$.message.places").isEmpty())
                .andExpect(jsonPath("$.message.notices[0]").value("PLACES_REMOVED"));
    }

    @Test
    void followUpQuestionsKnowTheConversationAndPreviousPlaces() throws Exception {
        long first = place("첫곳", "12");
        long second = place("둘째곳", "12");
        SERVER.aiReplies(
                toolCalls("search_places", "{\"keyword\":\"" + prefix + "첫곳\"}"), answer("첫곳이 좋아요.", first));
        String conversationId = json(ask(bearer, null, null, "어디 갈까?")).at("/conversation/id").asString();
        SERVER.aiRequests().clear();
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() == 1) {
                return toolCalls("search_places", "{\"keyword\":\"" + prefix + "\",\"exclude_previous\":true}",
                        "search_places", "{\"near_place_id\":\"" + first + "\",\"types\":[\"관광지\"]}");
            }
            results.add(lastToolResult(request));
            JsonNode messages = request.path("messages");
            results.add(objectMapper.readTree(messages.get(messages.size() - 2).path("content").asString()));
            return answer("둘째곳은 어때요?", second);
        });

        ask(bearer, conversationId, null, "거기 말고 다른 데").andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation.id").value(conversationId))
                .andExpect(jsonPath("$.message.places[0].attractionId").value(Long.toString(second)));

        String messages = SERVER.aiRequests().get(0).path("messages").toString();
        assertTrue(messages.contains("어디 갈까?") && messages.contains("첫곳이 좋아요."));
        assertTrue(messages.contains("previously_recommended") && messages.contains(prefix + "첫곳"));
        assertTrue(messages.contains(today().toString()), "오늘 날짜를 알려 준다");
        assertEquals(List.of(Long.toString(second)), ids(results.get(1)), "이미 추천한 곳은 빠진다");
        assertTrue(ids(results.get(0)).contains(Long.toString(second)));
        assertTrue(results.get(0).at("/places/0").has("distance_km"));
        mockMvc.perform(get("/api/v1/chat/conversations/" + conversationId + "/messages").param("limit", "1")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].question").value("거기 말고 다른 데"))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
    }

    // ---- AI로 보내는 정보 ----

    /** 함께 쓰는 여행(결정 D48): 멤버 이름과 누가 얼마 썼는지는 AI로 보내지 않는다. 멤버도 그 여행을 골라 물을 수 있다. */
    @Test
    void sharedTripSendsNoMemberNamesOrPerPersonSpending() throws Exception {
        long tripId = trip(today().minusDays(1), today().plusDays(1));
        long member = insertUser();
        insertMember(tripId, member);
        jdbcTemplate.update("UPDATE users SET nickname = '만든별명' WHERE id = ?", userId);
        jdbcTemplate.update("UPDATE users SET nickname = '멤버별명' WHERE id = ?", member);
        long mine = insertExpense(tripId, null, "food", 3_331, today());
        long theirs = insertExpense(tripId, null, "food", 4_441, today());
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                userId, mine);
        jdbcTemplate.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                member, theirs);
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() == 1) {
                return toolCalls("get_trip_summary", "{}");
            }
            results.add(lastToolResult(request));
            return answer("남은 예산은 42,228원이에요.");
        });

        ask(bearerFor(member), null, tripId, "예산 얼마나 남았어?").andExpect(status().isOk());

        JsonNode summary = results.get(0);
        assertEquals(List.of("region", "start_date", "end_date", "saved_place_count", "saved_places", "budget_won",
                "remaining_won"), List.copyOf(summary.propertyNames()));
        assertEquals(42_228, summary.path("remaining_won").asLong(), "합계만 보낸다");
        String sent = SERVER.aiRequests().stream().map(JsonNode::toString).collect(Collectors.joining());
        List<Object> secrets = new ArrayList<>(List.of("만든별명", "멤버별명", "3331", "3,331", "4441", "4,441",
                "recorded"));
        secrets.addAll(jdbcTemplate.queryForList(
                "SELECT login_id FROM users WHERE id IN (?, ?)", String.class, userId, member));
        for (Object secret : secrets) {
            assertFalse(sent.contains(secret.toString()), "AI 요청에 들어가면 안 되는 값: " + secret);
        }
        assertEquals(1, conversations(member), "대화는 물은 사람 것");
        assertEquals(0, conversations(userId));
    }

    @Test
    void sendsOnlyTheAllowedTripInformation() throws Exception {
        long tripId = trip(today().minusDays(1), today().plusDays(1));
        insertPlace(tripId, "담은장소", 12_345L);
        insertExpense(tripId, null, "food", 7_777, today());
        jdbcTemplate.update("UPDATE expenses SET merchant_name = '비밀상호' WHERE trip_id = ?", tripId);
        long otherTrip = insertTrip(otherUserId, today(), today(), 99_999L);
        jdbcTemplate.update("UPDATE users SET nickname = '비밀별명' WHERE id = ?", userId);
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() == 1) {
                return toolCalls("get_trip_summary",
                        "{\"trip_id\":\"" + otherTrip + "\",\"user_id\":\"" + otherUserId + "\"}");
            }
            results.add(lastToolResult(request));
            return answer("남은 예산은 42,223원이에요.");
        });

        ask(bearer, null, tripId, "예산 얼마나 남았어?").andExpect(status().isOk());

        JsonNode summary = results.get(0);
        assertEquals(List.of("region", "start_date", "end_date", "saved_place_count", "saved_places", "budget_won",
                "remaining_won"), List.copyOf(summary.propertyNames()));
        assertEquals("제주특별자치도", summary.path("region").asString());
        assertEquals(50_000, summary.path("budget_won").asLong(), "모델이 넣은 여행 ID는 무시한다");
        assertEquals(42_223, summary.path("remaining_won").asLong());
        assertEquals("{\"name\":\"담은장소\"}", summary.at("/saved_places/0").toString());

        String sent = SERVER.aiRequests().stream().map(JsonNode::toString).collect(Collectors.joining());
        Map<String, Object> user = jdbcTemplate.queryForMap("SELECT login_id, nickname FROM users WHERE id = ?", userId);
        Map<String, Object> expense = jdbcTemplate.queryForMap("SELECT memo FROM expenses WHERE trip_id = ?", tripId);
        String tripName = jdbcTemplate.queryForObject("SELECT name FROM trips WHERE id = ?", String.class, tripId);
        for (Object secret : List.of(user.get("login_id"), "비밀별명", expense.get("memo"), "비밀상호", tripName,
                "7777", "12345", "99999", API_KEY)) {
            assertFalse(sent.contains(secret.toString()), "AI 요청에 들어가면 안 되는 값: " + secret);
        }
    }

    @Test
    void logsNeitherConversationNorKeys(CapturedOutput output) throws Exception {
        SERVER.aiReplies(toolCalls("get_weather", "{\"region\":\"도구인자비밀\"}"), answer("답변비밀입니다."));
        ask(bearer, null, null, "질문비밀입니다").andExpect(status().isOk());
        SERVER.ai(request -> new Response(200, "{\"id\":\"x\",\"choices\":[],\"created\":1,\"model\":\"m\","
                + "\"object\":\"chat.completion\"}"));
        ask(bearer, null, null, "질문비밀입니다").andExpect(status().isBadGateway());
        SERVER.ai(request -> new Response(400, "{\"error\":{\"message\":\"질문비밀입니다\"}}"));
        ask(bearer, null, null, "질문비밀입니다").andExpect(status().isBadGateway());

        String log = output.getAll();
        assertTrue(log.contains("Chat question: result=SUCCEEDED aiCalls=2 toolCalls=1 promptTokens=200"));
        for (String secret : List.of("비밀", API_KEY, KMA_KEY, "serviceKey")) {
            assertFalse(log.contains(secret), "로그에 남으면 안 되는 값: " + secret);
        }
    }

    // ---- 날씨 ----

    @Test
    void readsShortAndMidTermForecastsAndNeverInventsTheRest() throws Exception {
        long tripId = trip(today().plusDays(1), today().plusDays(12));
        SERVER.kma(ChatApiIntegrationTest::forecasts);
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() % 2 == 1) {
                return toolCalls("get_weather", "{}");
            }
            results.add(lastToolResult(request));
            return answer("예보입니다.");
        });

        JsonNode message = json(ask(bearer, null, tripId, "여행 날씨 알려 줘").andExpect(status().isOk())).path("message");

        int lastDay = forecastDays(LocalDateTime.now(ZoneId.of("Asia/Seoul")));
        JsonNode days = results.get(0).path("days");
        assertEquals(lastDay, days.size());
        assertEquals(today().plusDays(1).toString(), days.get(0).path("date").asString());
        assertEquals("맑음, 비", days.get(0).path("summary").asString());
        assertEquals(3, days.get(0).path("min_celsius").asInt());
        assertEquals(12, days.get(0).path("max_celsius").asInt());
        assertEquals(70, days.get(0).path("max_rain_probability").asInt());
        assertEquals("09~11시", days.get(0).path("rain_hours").asString());
        assertEquals("흐리고 비", days.get(lastDay - 1).path("summary").asString());
        assertEquals(today().plusDays(lastDay + 1).datesUntil(today().plusDays(13)).map(LocalDate::toString).toList(),
                strings(results.get(0).path("no_forecast_dates")));
        assertEquals(List.of("WEATHER_OUT_OF_RANGE"), strings(message.path("notices")));
        assertEquals(List.of("KMA_SHORT_TERM", "KMA_MID_TERM"),
                message.path("sources").valueStream().map(source -> source.path("code").asString()).toList());
        assertFalse(message.at("/sources/0/issuedAt").isNull());
        KmaRequest shortTerm = SERVER.kmaRequests().get(0);
        assertEquals("getVilageFcst", shortTerm.operation());
        assertEquals(KMA_KEY, shortTerm.params().get("serviceKey"));
        assertEquals(List.of("53", "38"), List.of(shortTerm.params().get("nx"), shortTerm.params().get("ny")));
        assertTrue(SERVER.kmaRequests().stream().anyMatch(request -> "11G00000".equals(request.params().get("regId"))));

        int calls = SERVER.kmaRequests().size();
        ask(bearer, null, tripId, "날씨 다시").andExpect(status().isOk());
        assertEquals(calls, SERVER.kmaRequests().size(), "같은 지역과 발표 시각은 다시 부르지 않는다");
    }

    /**
     * 목 서버의 중기예보는 발표일부터 10일 뒤까지다. 오늘 06시 발표(06:30부터 받음)나 18시 발표가 최신이면 오늘 기준
     * 10일, 그 전(00:00~06:29)에는 어제 18시 발표가 최신이라 9일이다. 30분을 뺀 시각의 시만 보면 00:00~00:29가
     * 전날 23시가 되어 틀린다.
     */
    static int forecastDays(LocalDateTime now) {
        LocalDateTime published = now.minusMinutes(30);
        return published.toLocalDate().equals(now.toLocalDate()) && published.getHour() >= 6 ? 10 : 9;
    }

    @Test
    void forecastLengthFollowsTheLatestMidTermIssueAroundMidnight() {
        assertEquals(9, forecastDays(LocalDateTime.of(2026, 12, 23, 0, 10)));
        assertEquals(9, forecastDays(LocalDateTime.of(2026, 12, 23, 0, 29)));
        assertEquals(9, forecastDays(LocalDateTime.of(2026, 12, 23, 6, 10)));
        assertEquals(9, forecastDays(LocalDateTime.of(2026, 12, 23, 6, 29)));
        assertEquals(10, forecastDays(LocalDateTime.of(2026, 12, 23, 6, 30)));
        assertEquals(10, forecastDays(LocalDateTime.of(2026, 12, 23, 6, 40)));
        assertEquals(10, forecastDays(LocalDateTime.of(2026, 12, 23, 23, 50)));
        assertEquals(9, forecastDays(LocalDateTime.of(2027, 1, 1, 0, 10)));
    }

    @Test
    void answersWithoutWeatherWhenTheForecastFails() throws Exception {
        SERVER.kma(request -> new Response(200, "<OpenAPI_ServiceResponse><cmmMsgHeader>"
                + "<returnReasonCode>30</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>"));
        List<JsonNode> results = new ArrayList<>();
        SERVER.ai(request -> {
            if (SERVER.aiRequests().size() == 1) {
                return toolCalls("get_weather", "{\"region\":\"부산\"}");
            }
            results.add(lastToolResult(request));
            return answer("날씨는 확인하지 못했어요.");
        });

        ask(bearer, null, null, "부산 날씨").andExpect(status().isOk())
                .andExpect(jsonPath("$.message.notices[0]").value("WEATHER_UNAVAILABLE"))
                .andExpect(jsonPath("$.message.sources").isEmpty());

        assertEquals(0, results.get(0).path("days").size());
        assertEquals(3, results.get(0).path("unavailable_dates").size());
        assertEquals(1, SERVER.kmaRequests().size(), "키 오류가 나면 잠시 다시 부르지 않는다");
        mockMvc.perform(get("/api/v1/chat/status").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.weatherAvailable").value(false));
    }

    // ---- 도구 한도와 잘못된 응답 ----

    @Test
    void stopsToolLoopsAndTellsTheModelToAnswer() throws Exception {
        SERVER.ai(request -> "none".equals(request.path("tool_choice").asString())
                ? answer("여기까지 확인했어요.")
                : toolCalls("get_app_help", "{\"topic\":\"알림\"}", "no_such_tool", "{}", "get_app_help", "not json"));

        ask(bearer, null, null, "알림은 어떻게 켜?").andExpect(status().isOk());

        assertEquals(4, SERVER.aiRequests().size(), "도구 8번을 넘으면 더 부르지 않는다");
        String conversation = SERVER.aiRequests().get(3).path("messages").toString();
        assertTrue(conversation.contains("밤 11시"));
        assertTrue(conversation.contains("없는 도구다") && conversation.contains("올바른 JSON이 아니다"));
    }

    @Test
    void acceptsPlainTextButRejectsBrokenAnswers() throws Exception {
        SERVER.aiReplies(content("안녕하세요.\u0000\u202e"));
        ask(bearer, null, null, "안녕").andExpect(status().isOk())
                .andExpect(jsonPath("$.message.answer").value("안녕하세요."));
        SERVER.aiReplies(content("{\"answer\": \"잘린"));
        String key = key();
        ask(bearer, key, body(null, null, "안녕")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("CHAT_AI_ERROR"));
        assertEquals(28, remaining(bearer), "AI가 일을 한 질문은 센다");
        // 같은 키는 AI를 다시 부르지 않고 같은 오류를 돌려준다.
        ask(bearer, key, body(null, null, "안녕")).andExpect(status().isBadGateway());
        assertEquals(2, SERVER.aiRequests().size());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_turns WHERE user_id = ? AND state = 'FAILED' AND question IS NULL",
                Integer.class, userId));
    }

    @Test
    void timeoutIsCountedAndReplayed() throws Exception {
        SERVER.ai(request -> {
            sleep(3_000);
            return answer("늦은 답");
        });
        String key = key();
        ask(bearer, key, body(null, null, "느린 질문")).andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("CHAT_TIMEOUT"));
        ask(bearer, key, body(null, null, "느린 질문")).andExpect(status().isGatewayTimeout());
        assertEquals(1, SERVER.aiRequests().size());
        assertEquals(29, remaining(bearer));
    }

    @Test
    void refusedQuestionsAreNotCountedAndCanBeRetriedWithTheSameKey() throws Exception {
        SERVER.ai(request -> new Response(429, "{\"error\":{\"message\":\"quota\"}}"));
        String key = key();
        ask(bearer, key, body(null, null, "질문")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("CHAT_AI_ERROR"));
        assertEquals(1, SERVER.aiRequests().size(), "자동으로 재시도하지 않는다");
        assertEquals(30, remaining(bearer));
        assertEquals(0, serviceCount());
        SERVER.aiReplies(answer("이제 됩니다."));
        ask(bearer, key, body(null, null, "질문")).andExpect(status().isOk());
        assertEquals(29, remaining(bearer));
        assertEquals(1, serviceCount());
    }

    // ---- 중복 전송 ----

    @Test
    void resendingTheSameQuestionReturnsTheStoredAnswer() throws Exception {
        SERVER.aiReplies(answer("한 번만 답합니다."));
        String key = key();
        JsonNode first = json(ask(bearer, key, body(null, null, "질문")).andExpect(status().isOk()));
        JsonNode second = json(ask(bearer, key, body(null, null, "질문")).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")));

        assertEquals(first, second);
        assertEquals(1, SERVER.aiRequests().size());
        ask(bearer, key, body(null, null, "다른 질문")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        // 다른 사용자의 같은 키는 서로 관계없다.
        SERVER.aiReplies(answer("다른 사람의 답"));
        ask(otherBearer, key, body(null, null, "질문")).andExpect(status().isOk())
                .andExpect(jsonPath("$.message.answer").value("다른 사람의 답"));
    }

    @Test
    void rejectsParallelQuestionsOfOneUserAndTooManyAtOnce() throws Exception {
        long third = insertUser();
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        SERVER.ai(request -> {
            started.countDown();
            await(release);
            return answer("끝");
        });
        String key = key();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> mine = executor.submit(() -> statusOf(ask(bearer, key, body(null, null, "질문"))));
            while (started.getCount() == 2) {
                sleep(20);
            }
            ask(bearer, key, body(null, null, "질문")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("IDEMPOTENCY_IN_PROGRESS"))
                    .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
            ask(bearer, key(), body(null, null, "또 질문")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CHAT_IN_PROGRESS"));
            Future<Integer> others = executor.submit(() -> statusOf(ask(otherBearer, null, null, "질문")));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            ask(bearer, key(), body(null, null, "또 질문")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("CHAT_BUSY"))
                    .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
            release.countDown();
            assertEquals(200, mine.get(10, TimeUnit.SECONDS));
            assertEquals(200, others.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", third);
        }
        assertEquals(29, remaining(bearer), "거절한 질문은 세지 않는다");
    }

    /** 서버가 멈춰 끝나지 못한 질문이 남아도 다음 질문을 막지 않는다. */
    @Test
    void abandonedQuestionDoesNotBlockTheUser() throws Exception {
        SERVER.aiReplies(answer("답"));
        jdbcTemplate.update(
                """
                INSERT INTO chat_turns (user_id, key_digest, request_fingerprint, state, created_at)
                VALUES (?, ?, ?, 'IN_PROGRESS', ?)
                """,
                userId, new byte[32], new byte[32], Timestamp.from(Instant.now().minusSeconds(600)));
        ask(bearer, null, null, "질문").andExpect(status().isOk());
        assertEquals("CHAT_TIMEOUT", jdbcTemplate.queryForObject(
                "SELECT error_code FROM chat_turns WHERE user_id = ? AND key_digest = ?",
                String.class, userId, new byte[32]));
    }

    /** 처리 중에 서버가 멈춘 질문을 같은 키로 다시 보내면 잠시 409였다가 504로 끝난다. */
    @Test
    void interruptedQuestionEndsAsTimeoutForTheSameKey() throws Exception {
        SERVER.aiReplies(answer("답"));
        String key = key();
        ask(bearer, key, body(null, null, "질문")).andExpect(status().isOk());
        for (int[] expected : new int[][] {{60, 409}, {80, 504}}) {
            jdbcTemplate.update("UPDATE chat_turns SET state = 'IN_PROGRESS', created_at = ? WHERE user_id = ?",
                    Timestamp.from(Instant.now().minusSeconds(expected[0])), userId);
            ask(bearer, key, body(null, null, "질문")).andExpect(status().is(expected[1]));
        }
        assertEquals(1, SERVER.aiRequests().size());
    }

    // ---- 한도 ----

    @Test
    void dailyLimitsRejectBeforeCallingTheAi() throws Exception {
        jdbcTemplate.update("INSERT INTO chat_daily_usage (user_id, usage_date, request_count) VALUES (?, ?, 29)",
                userId, Date.valueOf(today()));
        SERVER.aiReplies(answer("마지막 답"));
        String answered = key();
        ask(bearer, answered, body(null, null, "질문")).andExpect(status().isOk())
                .andExpect(jsonPath("$.usage.remaining").value(0));
        String rejected = key();
        ask(bearer, rejected, body(null, null, "질문")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("CHAT_DAILY_LIMIT_EXCEEDED"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        // 이미 만든 답은 한도를 다 썼어도 다시 받을 수 있다.
        ask(bearer, answered, body(null, null, "질문")).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"));

        resetServiceCount(300);
        ask(otherBearer, null, null, "질문").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("CHAT_SERVICE_LIMIT_EXCEEDED"));
        mockMvc.perform(get("/api/v1/chat/status").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.unavailableReason").value("SERVICE_LIMIT_REACHED"))
                .andExpect(jsonPath("$.usage.remaining").value(30));
        assertEquals(1, SERVER.aiRequests().size());

        // 거절된 키는 남지 않아 한도가 풀린 뒤 그대로 다시 쓴다.
        resetServiceCount(0);
        jdbcTemplate.update("UPDATE chat_daily_usage SET request_count = 0 WHERE user_id = ?", userId);
        SERVER.aiReplies(answer("다음 날의 답"));
        ask(bearer, rejected, body(null, null, "질문")).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Idempotency-Replayed"));
    }

    @Test
    void concurrentQuestionsNeverExceedTheLimits() throws Exception {
        List<Long> users = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            users.add(insertUser());
        }
        resetServiceCount(295);
        try {
            assertEquals(Map.of("OK", 5, "CHAT_SERVICE_LIMIT_EXCEEDED", 7), beginAll(users));
            assertEquals(300, serviceCount());
            // 한 사용자가 동시에 여러 개를 보내면 하나만 접수한다.
            resetServiceCount(0);
            assertEquals(Map.of("OK", 1, "CHAT_IN_PROGRESS", 11),
                    beginAll(new ArrayList<>(java.util.Collections.nCopies(12, userId))));
            assertEquals(1, serviceCount());
        } finally {
            for (long id : users) {
                jdbcTemplate.update("DELETE FROM chat_turns WHERE user_id = ?", id);
                jdbcTemplate.update("DELETE FROM chat_daily_usage WHERE user_id = ?", id);
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", id);
            }
        }
    }

    private Map<String, Integer> beginAll(List<Long> users) throws Exception {
        Map<String, Integer> results = new HashMap<>();
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger sequence = new AtomicInteger();
        try (ExecutorService executor = Executors.newFixedThreadPool(users.size())) {
            List<Future<String>> futures = users.stream().map(id -> executor.submit(() -> {
                byte[] digest = new byte[32];
                digest[0] = (byte) sequence.incrementAndGet();
                go.await();
                try {
                    turnStore.begin(new ChatTurnStore.Request(id, digest, digest, null, null));
                    return "OK";
                } catch (ApiException exception) {
                    return exception.code();
                }
            })).toList();
            go.countDown();
            for (Future<String> future : futures) {
                results.merge(future.get(30, TimeUnit.SECONDS), 1, Integer::sum);
            }
        }
        return results;
    }

    // ---- 소유권과 검증 ----

    @Test
    void hidesOtherUsersTripsAndConversations() throws Exception {
        SERVER.aiReplies(answer("답"));
        String conversationId = json(ask(otherBearer, null, null, "남의 질문")).at("/conversation/id").asString();
        long otherTrip = insertTrip(otherUserId, today(), today());
        long deletedTrip = insertTrip(userId, today(), today());
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW() WHERE id = ?", deletedTrip);

        // 남의 것, 지운 것, 없는 것의 응답이 같다.
        for (long trip : new long[] {otherTrip, deletedTrip, Long.MAX_VALUE}) {
            notFound(ask(bearer, null, trip, "질문"), "tripId");
        }
        notFound(ask(bearer, conversationId, null, "질문"), "conversationId");
        notFound(ask(bearer, Long.toString(Long.MAX_VALUE), null, "질문"), "conversationId");
        mockMvc.perform(get("/api/v1/chat/conversations/" + conversationId + "/messages")
                .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/chat/conversations/" + conversationId)
                .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/chat/conversations")
                .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isNoContent());

        assertEquals(1, SERVER.aiRequests().size());
        assertEquals(30, remaining(bearer));
        assertEquals(1, conversations(otherUserId));
        mockMvc.perform(get("/api/v1/chat/status")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/chat/messages").contentType(MediaType.APPLICATION_JSON)
                .content(body(null, null, "질문"))).andExpect(status().isUnauthorized());
    }

    @Test
    void validatesRequests() throws Exception {
        ask(bearer, key(), body(null, null, "  ")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("message"))
                .andExpect(jsonPath("$.errors[0].code").value("NOT_BLANK"));
        ask(bearer, key(), body(null, null, "가".repeat(501))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].code").value("SIZE"));
        ask(bearer, key(), "{\"message\":\"질문\",\"tripId\":1}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("conversationId"))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_ID"))
                .andExpect(jsonPath("$.errors[1].field").value("tripId"));
        ask(bearer, "not-a-key", body(null, null, "질문")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));
        mockMvc.perform(post("/api/v1/chat/messages").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body(null, null, "질문")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        assertEquals(0, SERVER.aiRequests().size());
        assertEquals(30, remaining(bearer));
    }

    // ---- 삭제와 보관 ----

    @Test
    void deletingWhileAnsweringStoresNothingAndTheSameKeyCannotBringItBack() throws Exception {
        SERVER.aiReplies(answer("첫 답"));
        String firstKey = key();
        String conversationId = json(ask(bearer, firstKey, body(null, null, "질문"))).at("/conversation/id").asString();
        SERVER.ai(request -> {
            turnStore.delete(userId, Long.parseLong(conversationId));
            return answer("지운 뒤의 답");
        });
        notFound(ask(bearer, conversationId, null, "이어서"), "conversationId");
        // 답은 받지 못했지만 저장됐던 질문을 대화를 지운 뒤 다시 보낸 경우
        notFound(ask(bearer, firstKey, body(null, null, "질문")), "conversationId");

        SERVER.ai(request -> {
            turnStore.deleteAll(userId);
            return answer("모두 지운 뒤의 답");
        });
        String newKey = key();
        notFound(ask(bearer, newKey, body(null, null, "새 질문")), "conversationId");
        notFound(ask(bearer, newKey, body(null, null, "새 질문")), "conversationId");

        assertEquals(3, SERVER.aiRequests().size());
        assertEquals(0, conversations(userId));
        assertEquals(0, jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM chat_turns WHERE user_id = ?
                AND (question IS NOT NULL OR answer IS NOT NULL OR places IS NOT NULL OR state <> 'FAILED')
                """,
                Integer.class, userId));
        assertEquals(27, remaining(bearer));
    }

    private static void notFound(ResultActions actions, String field) throws Exception {
        actions.andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.errors[0].field").value(field))
                .andExpect(jsonPath("$.errors[0].code").value("NOT_FOUND"));
    }

    @Test
    void withdrawalWhileAnsweringLeavesNothing() throws Exception {
        SERVER.ai(request -> {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                assertNotNull(withdrawalRepository.lockUser(userId));
                withdrawalRepository.lockTrips(userId);
                withdrawalRepository.deleteAll(userId);
            });
            return answer("탈퇴한 뒤의 답");
        });
        ask(bearer, null, null, "질문").andExpect(status().isUnauthorized());
        for (String table : List.of("chat_turns", "chat_conversations", "chat_daily_usage")) {
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Integer.class, userId), table);
        }
    }

    @Test
    void conversationsDisappearAfterThirtyDays() throws Exception {
        SERVER.ai(request -> answer("답"));
        String expired = json(ask(bearer, null, null, "오래된 질문")).at("/conversation/id").asString();
        long tripId = trip(today(), today());
        String alive = json(ask(bearer, null, tripId, "최근 질문")).at("/conversation/id").asString();
        age(expired, Duration.ofDays(30).plusSeconds(1));
        age(alive, Duration.ofDays(30).minusMinutes(5));

        mockMvc.perform(get("/api/v1/chat/conversations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(alive));
        ask(bearer, expired, null, "이어서").andExpect(status().isNotFound());
        assertEquals(2, conversations(userId));

        retentionService.purge();

        assertEquals(1, conversations(userId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_turns WHERE user_id = ?", Integer.class, userId));
        // 이어서 물으면 보관 기간이 마지막 질문부터 다시 시작한다.
        ask(bearer, alive, tripId, "이어서").andExpect(status().isOk());
        assertTrue(jdbcTemplate.queryForObject("SELECT last_message_at FROM chat_conversations WHERE id = ?",
                Timestamp.class, alive).toInstant().isAfter(Instant.now().minusSeconds(60)));
    }

    // ---- 여행별 대화(결정 D43) ----

    @Test
    void eachTripAndNoTripHaveOneContinuingConversation() throws Exception {
        long tripA = trip(today(), today());
        long tripB = trip(today(), today());
        assertEquals(List.of(), listed(Long.toString(tripA)));
        SERVER.ai(request -> answer("답"));
        String a = conversationOf(ask(bearer, null, tripA, "A 첫 질문"));
        String b = conversationOf(ask(bearer, null, tripB, "B 첫 질문"));
        String none = conversationOf(ask(bearer, null, null, "여행 없는 질문"));
        assertEquals(3, java.util.Set.of(a, b, none).size());

        // 대화 ID 없이 물어도 그 여행의 대화에 이어지고 AI도 앞 대화를 안다. 다른 여행의 대화는 섞이지 않는다.
        SERVER.aiRequests().clear();
        ask(bearer, null, tripA, "A 둘째 질문").andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation.id").value(a))
                .andExpect(jsonPath("$.conversation.title").value("A 첫 질문"))
                .andExpect(jsonPath("$.conversation.tripId").value(Long.toString(tripA)));
        String sent = SERVER.aiRequests().get(0).path("messages").toString();
        assertTrue(sent.contains("A 첫 질문"));
        assertFalse(sent.contains("B 첫 질문") || sent.contains("여행 없는 질문"));
        assertEquals(none, conversationOf(ask(bearer, null, null, "여행 없는 둘째 질문")));

        assertEquals(List.of(a), listed(Long.toString(tripA)));
        assertEquals(List.of(b), listed(Long.toString(tripB)));
        assertEquals(List.of(none), listed("none"));
        assertEquals(List.of(none, a, b), listed(null));
        assertEquals(List.of("A 둘째 질문", "A 첫 질문"), questions(a));

        // 하나만 지우면 나머지는 그대로다.
        mockMvc.perform(delete("/api/v1/chat/conversations/" + a).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        assertEquals(List.of(), listed(Long.toString(tripA)));
        assertEquals(List.of(none, b), listed(null));
        assertFalse(a.equals(conversationOf(ask(bearer, null, tripA, "지운 뒤 질문"))));
    }

    @Test
    void rejectsAConversationOfAnotherTripWithoutCountingIt() throws Exception {
        long tripA = trip(today(), today());
        long tripB = trip(today(), today());
        SERVER.ai(request -> answer("답"));
        String a = conversationOf(ask(bearer, null, tripA, "질문"));
        String none = conversationOf(ask(bearer, null, null, "질문"));

        String key = key();
        ask(bearer, key, body(a, tripB, "질문")).andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE,
                        org.hamcrest.Matchers.startsWith("application/problem+json")))
                .andExpect(jsonPath("$.code").value("CHAT_TRIP_MISMATCH"))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER));
        for (ResultActions mismatch : List.of(ask(bearer, a, null, "질문"), ask(bearer, none, tripA, "질문"))) {
            mismatch.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHAT_TRIP_MISMATCH"));
        }

        assertEquals(2, SERVER.aiRequests().size());
        assertEquals(28, remaining(bearer));
        ask(bearer, key, body(null, tripB, "질문")).andExpect(status().isOk());
    }

    @Test
    void validatesTheTripFilter() throws Exception {
        long other = insertTrip(otherUserId, today(), today());
        long deleted = insertTrip(userId, today(), today());
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW() WHERE id = ?", deleted);
        for (long tripId : new long[] {other, deleted, Long.MAX_VALUE}) {
            notFound(list(Long.toString(tripId)), "tripId");
        }
        for (String tripId : List.of("", "0", "-1", "abc", "NONE", "99999999999999999999")) {
            list(tripId).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.errors[0].field").value("tripId"))
                    .andExpect(jsonPath("$.errors[0].code").value("INVALID_ID"));
        }
    }

    /** V15 전에 삭제된 여행의 대화는 묶음에 들지 않는다. 여러 개여도 되고 읽기와 지우기만 된다. */
    @Test
    void conversationsOfTripsDeletedBeforeTheMergeAreReadOnly() throws Exception {
        long deleted = insertTrip(userId, today(), today());
        List<String> old = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            old.add(Long.toString(insertConversation(deleted, null, Duration.ofDays(i))));
        }
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW() WHERE id = ?", deleted);
        SERVER.ai(request -> answer("답"));

        assertEquals(old, listed(null));
        assertEquals(List.of(), listed("none"));
        assertEquals(List.of(), questions(old.get(0)));
        ask(bearer, old.get(0), null, "이어서").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHAT_TRIP_MISMATCH"));
        notFound(ask(bearer, old.get(0), deleted, "이어서"), "tripId");
        String none = conversationOf(ask(bearer, null, null, "여행 없는 질문"));
        assertFalse(old.contains(none));
        mockMvc.perform(delete("/api/v1/chat/conversations/" + old.get(0)).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        assertEquals(List.of(none, old.get(1)), listed(null));
    }

    @Test
    void deletingATripDeletesOnlyItsConversation() throws Exception {
        long tripA = trip(today(), today());
        long tripB = trip(today(), today());
        SERVER.ai(request -> answer("답"));
        String key = key();
        String a = conversationOf(ask(bearer, key, body(null, tripA, "A 질문")));
        String b = conversationOf(ask(bearer, null, tripB, "B 질문"));

        // 버전이 틀려 여행을 지우지 못하면 대화도 그대로다.
        mockMvc.perform(delete("/api/v1/trips/" + tripA).header(HttpHeaders.AUTHORIZATION, bearer)
                .header(HttpHeaders.IF_MATCH, "\"99\"")).andExpect(status().isPreconditionFailed());
        assertEquals(List.of(a), listed(Long.toString(tripA)));
        deleteTrip(tripA);

        assertEquals(List.of(b), listed(null));
        mockMvc.perform(get("/api/v1/chat/conversations/" + a + "/messages").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_turns WHERE user_id = ? AND question = 'A 질문'", Integer.class, userId));
        notFound(ask(bearer, key, body(null, tripA, "A 질문")), "tripId");
    }

    @Test
    void deletingTheTripWhileAnsweringStoresNothing() throws Exception {
        SERVER.ai(request -> answer("답"));
        for (boolean existing : new boolean[] {false, true}) {
            long tripId = trip(today(), today());
            if (existing) {
                ask(bearer, null, tripId, "첫 질문").andExpect(status().isOk());
            }
            int before = remaining(bearer);
            SERVER.ai(request -> {
                deleteTrip(tripId);
                return answer("여행을 지운 뒤의 답");
            });
            String key = key();
            notFound(ask(bearer, key, body(null, tripId, "질문")), "tripId");
            notFound(ask(bearer, key, body(null, tripId, "질문")), "tripId");
            assertEquals(before - 1, remaining(bearer), "AI를 이미 썼으므로 센다");
            assertEquals(0, conversations(userId));
            SERVER.ai(request -> answer("답"));
        }
    }

    /** 하루 사용량 행으로 한 줄로 서지 못하는 경우(자정)에도 여행마다 대화는 하나다. 기한이 지난 대화가 자리를 차지해도 같다. */
    @Test
    void simultaneousFirstAnswersShareOneConversation() throws Exception {
        long tripId = trip(today(), today());
        for (Long trip : java.util.Arrays.asList(null, tripId)) {
            for (boolean expired : new boolean[] {false, true}) {
                jdbcTemplate.update("DELETE FROM chat_conversations WHERE user_id = ?", userId);
                Long old = expired
                        ? insertConversation(trip, trip == null ? 0L : trip, Duration.ofDays(30).plusSeconds(1)) : null;
                List<java.util.concurrent.Callable<String>> answers = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    answers.add(completion(trip));
                }
                assertEquals(java.util.Collections.nCopies(5, "OK"), together(answers));
                assertEquals(1, conversations(userId));
                assertEquals(5, jdbcTemplate.queryForObject(
                        """
                        SELECT COUNT(*) FROM chat_turns t JOIN chat_conversations c ON c.id = t.conversation_id
                        WHERE c.user_id = ? AND c.id <> ?
                        """, Integer.class, userId, old == null ? 0 : old));
            }
        }
    }

    /** 정리되지 않은 만료 대화가 있어도 새 대화로 시작하고 옛 질문은 보이지 않는다. */
    @Test
    void expiredConversationIsReplacedByANewOne() throws Exception {
        SERVER.ai(request -> answer("답"));
        String expired = conversationOf(ask(bearer, null, null, "오래된 질문"));
        age(expired, Duration.ofDays(30).plusSeconds(1));
        SERVER.aiRequests().clear();

        String fresh = conversationOf(ask(bearer, null, null, "새 질문"));

        assertFalse(expired.equals(fresh));
        assertFalse(SERVER.aiRequests().get(0).path("messages").toString().contains("오래된 질문"));
        assertEquals(List.of("새 질문"), questions(fresh));
        assertEquals(1, conversations(userId));
    }

    @Test
    void tripDeletionAndAnswerStorageNeverLeaveAConversation() throws Exception {
        for (int i = 0; i < 15; i++) {
            long tripId = trip(today(), today());
            if (i % 2 == 0) {
                insertConversation(tripId, tripId, Duration.ZERO);
            }
            List<String> results = together(List.of(completion(tripId), () -> {
                deleteTrip(tripId);
                return "OK";
            }));
            assertTrue(List.of("OK", "RESOURCE_NOT_FOUND").contains(results.get(0)), results.get(0));
            assertEquals("OK", results.get(1));
            assertEquals(0, conversations(userId));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM chat_turns WHERE user_id = ? AND question IS NOT NULL", Integer.class, userId));
        }
    }

    /** 합쳐서 사라진 대화 ID로 보냈던 질문도 같은 키와 본문이면 저장된 답을 준다. 합치기 기록은 보관 기간 뒤 지운다. */
    @Test
    void questionsAskedBeforeTheMergeCanStillBeReplayed() throws Exception {
        long tripId = trip(today(), today());
        SERVER.ai(request -> answer("답"));
        String firstKey = key();
        String old = conversationOf(ask(bearer, firstKey, body(null, tripId, "처음")));
        String followKey = key();
        ask(bearer, followKey, body(old, tripId, "이어서")).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE chat_conversations SET scope_trip_id = NULL WHERE id = ?", old);
        String recent = conversationOf(ask(bearer, null, tripId, "나중 대화"));
        assertFalse(old.equals(recent));

        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(false, false, "UTF-8",
                new org.springframework.core.io.ClassPathResource("db/migration/V15__merge_chat_conversations.sql"))
                .execute(dataSource);

        assertEquals(List.of(recent), listed(Long.toString(tripId)));
        assertEquals(List.of("나중 대화", "이어서", "처음"), questions(recent));
        for (ResultActions replay : List.of(ask(bearer, firstKey, body(null, tripId, "처음")),
                ask(bearer, followKey, body(old, tripId, "이어서")))) {
            replay.andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                    .andExpect(jsonPath("$.conversation.id").value(recent));
        }
        assertEquals(3, SERVER.aiRequests().size());
        notFound(ask(bearer, old, tripId, "사라진 대화"), "conversationId");

        String records = "SELECT COUNT(*) FROM chat_merge_conversations WHERE user_id = ?";
        assertEquals(2, jdbcTemplate.queryForObject(records, Integer.class, userId));
        jdbcTemplate.update("UPDATE chat_merge_conversations SET last_message_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(30).plusSeconds(1))), userId);
        retentionService.purge();
        assertEquals(0, jdbcTemplate.queryForObject(records, Integer.class, userId));
        assertEquals(List.of(recent), listed(Long.toString(tripId)));
    }

    /** 접수까지 끝난 첫 질문의 저장. 접수 때는 그 여행의 대화가 없었다. */
    private java.util.concurrent.Callable<String> completion(Long tripId) {
        byte[] digest = UUID.randomUUID().toString().substring(0, 32).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        long turnId = chatRepository.insertTurn(userId, null, digest, digest, Instant.now());
        return () -> {
            try {
                turnStore.complete(new ChatTurnStore.Request(userId, digest, digest, null, tripId),
                        new ChatTurnStore.Started(turnId, today(), null, null, null), "제목",
                        new ChatRepository.CompletedTurn("질문", "답", "[]", "[]", "[]", 1, 1, 1));
                return "OK";
            } catch (ApiException exception) {
                return exception.code();
            }
        };
    }

    private static List<String> together(List<java.util.concurrent.Callable<String>> tasks) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<String>> futures = tasks.stream().map(task -> executor.submit(() -> {
                go.await();
                return task.call();
            })).toList();
            go.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private void deleteTrip(long tripId) {
        try {
            mockMvc.perform(delete("/api/v1/trips/" + tripId).header(HttpHeaders.AUTHORIZATION, bearer)
                    .header(HttpHeaders.IF_MATCH, "\"0\"")).andExpect(status().isNoContent());
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private long insertConversation(Long tripId, Long scope, Duration age) {
        Timestamp at = Timestamp.from(Instant.now().minus(age));
        jdbcTemplate.update(
                """
                INSERT INTO chat_conversations (user_id, trip_id, scope_trip_id, title, created_at, last_message_at)
                VALUES (?, ?, ?, 'it', ?, ?)
                """,
                userId, tripId, scope, at, at);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM chat_conversations WHERE user_id = ?", Long.class, userId);
    }

    private ResultActions list(String tripId) throws Exception {
        var request = get("/api/v1/chat/conversations").header(HttpHeaders.AUTHORIZATION, bearer);
        return mockMvc.perform(tripId == null ? request : request.param("tripId", tripId));
    }

    private List<String> listed(String tripId) throws Exception {
        List<String> ids = new ArrayList<>();
        json(list(tripId).andExpect(status().isOk())).path("items").forEach(item -> ids.add(item.path("id").asString()));
        return ids;
    }

    private List<String> questions(String conversationId) throws Exception {
        List<String> questions = new ArrayList<>();
        json(mockMvc.perform(get("/api/v1/chat/conversations/" + conversationId + "/messages")
                .header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk()))
                .path("items").forEach(item -> questions.add(item.path("question").asString()));
        return questions;
    }

    private String conversationOf(ResultActions actions) throws Exception {
        return json(actions.andExpect(status().isOk())).at("/conversation/id").asString();
    }

    // ---- 도움 메서드 ----

    private ResultActions ask(String authorization, String conversationId, Long tripId, String message)
            throws Exception {
        return ask(authorization, key(), body(conversationId, tripId, message));
    }

    private ResultActions ask(String authorization, String key, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/chat/messages")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String body(String conversationId, Long tripId, String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("conversationId", conversationId);
        body.put("tripId", tripId == null ? null : tripId.toString());
        body.put("message", message);
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode json(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsByteArray());
    }

    private static int statusOf(ResultActions actions) {
        return actions.andReturn().getResponse().getStatus();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private int remaining(String authorization) throws Exception {
        return json(mockMvc.perform(get("/api/v1/chat/status").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isOk())).at("/usage/remaining").asInt();
    }

    private int conversations(long owner) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_conversations WHERE user_id = ?", Integer.class, owner);
    }

    private void age(String conversationId, Duration age) {
        jdbcTemplate.update("UPDATE chat_conversations SET last_message_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(age)), conversationId);
    }

    private void resetServiceCount(int count) {
        jdbcTemplate.update(
                """
                INSERT INTO daily_call_counters (usage_date, counter_key, call_count) VALUES (?, 'chat:questions', ?)
                ON DUPLICATE KEY UPDATE call_count = VALUES(call_count)
                """,
                Date.valueOf(today()), count);
    }

    private int serviceCount() {
        return jdbcTemplate.queryForObject(
                "SELECT call_count FROM daily_call_counters WHERE usage_date = ? AND counter_key = 'chat:questions'",
                Integer.class, Date.valueOf(today()));
    }

    private long trip(LocalDate start, LocalDate end) {
        long tripId = insertTrip(userId, start, end);
        jdbcTemplate.update("UPDATE trips SET region_id = ? WHERE id = ?", jeju, tripId);
        return tripId;
    }

    private long place(String name, String contentType) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
                """
                INSERT INTO attractions (external_content_id, external_content_type, region_id, name, address,
                                         latitude, longitude, synced_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, '제주특별자치도 제주시 테스트로 1', 33.49, 126.53, ?, ?, ?)
                """,
                prefix + name, contentType, jeju, prefix + name, now, now, now);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM attractions WHERE external_content_id = ?", Long.class, prefix + name);
    }

    private long festival(String name, LocalDate start, LocalDate end) {
        long id = place(name, "15");
        jdbcTemplate.update("UPDATE attractions SET event_start_date = ?, event_end_date = ? WHERE id = ?",
                start == null ? null : Date.valueOf(start), end == null ? null : Date.valueOf(end), id);
        return id;
    }

    /** 단기예보는 내일부터 모레까지, 중기예보는 발표일 기준 4일 뒤부터(저녁 발표는 5일 뒤부터) 10일 뒤까지 준다. */
    private static Response forecasts(KmaRequest request) {
        if ("getVilageFcst".equals(request.operation())) {
            List<Map<String, String>> items = new ArrayList<>();
            for (int day = 1; day <= 3; day++) {
                for (int hour = 0; hour < 24; hour++) {
                    item(items, day, hour, "TMP", Integer.toString(hour == 5 ? 3 : 12));
                    item(items, day, hour, "SKY", "1");
                    item(items, day, hour, "POP", hour == 9 ? "70" : "0");
                    item(items, day, hour, "PTY", hour == 9 || hour == 10 ? "1" : "0");
                }
            }
            return kmaItems(items);
        }
        LocalDate issued = LocalDate.parse(request.params().get("tmFc").substring(0, 8), BASIC);
        int first = request.params().get("tmFc").endsWith("1800") ? 5 : 4;
        Map<String, Object> item = new HashMap<>(Map.of("regId", request.params().get("regId")));
        for (int day = first; day <= 10; day++) {
            for (String half : day < 8 ? List.of("Am", "Pm") : List.of("")) {
                item.put("wf" + day + half, "흐리고 비");
                item.put("rnSt" + day + half, 60);
            }
            item.put("taMin" + day, 5);
            item.put("taMax" + day, 11);
        }
        return issued.isBefore(today().minusDays(1)) ? kmaNoData() : kmaItems(List.of(item));
    }

    private static void item(List<Map<String, String>> items, int day, int hour, String category, String value) {
        items.add(Map.of("fcstDate", BASIC.format(today().plusDays(day)), "fcstTime", "%02d00".formatted(hour),
                "category", category, "fcstValue", value));
    }

    private static List<String> ids(JsonNode result) {
        return result.path("places").valueStream().map(place -> place.path("id").asString()).toList();
    }

    private static List<String> strings(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
