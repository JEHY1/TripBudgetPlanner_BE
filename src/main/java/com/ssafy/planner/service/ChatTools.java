package com.ssafy.planner.service;

import com.ssafy.planner.model.ChatPlaceRecord;
import com.ssafy.planner.model.RegionRecord;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.BudgetRepository;
import com.ssafy.planner.repository.ChatPlaceRepository;
import com.ssafy.planner.repository.ChatPlaceRepository.AreaCenter;
import com.ssafy.planner.repository.ChatPlaceRepository.PlaceFilter;
import com.ssafy.planner.repository.ChatPlaceRepository.Point;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.service.ChatWeatherService.Day;
import com.ssafy.planner.service.ChatWeatherService.Forecast;
import com.ssafy.planner.service.ChatWeatherService.Location;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 챗봇이 쓰는 도구. 모두 읽기 전용이다. 사용자와 여행은 {@link ChatContext}에서만 정하고 모델의 인자로 받지 않는다.
 * AI로 나가는 여행 정보는 고른 여행의 지역, 기간, 담은 장소 이름, 예산, 남은 금액뿐이다(결정 D42).
 * 여행 이름, 소비 내역, 메모, 상호, 사용자 정보는 여기서 절대 넣지 않는다.
 */
@Component
class ChatTools {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatTools.class);
    private static final DateTimeFormatter ISSUED =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Seoul"));
    private static final int MAX_PLACES = 10;
    private static final int MAX_FESTIVALS = 10;
    private static final int MAX_UNKNOWN_FESTIVALS = 3;
    private static final int MAX_SAVED_PLACES = 50;
    private static final int MAX_DETAILS = 3;
    private static final int MAX_ARGUMENT_LENGTH = 50;
    private static final int NEAR_RADIUS_METERS = 20_000;
    private static final int MAX_DESCRIPTION = 1000;
    private static final Duration DETAIL_TIMEOUT = Duration.ofSeconds(4);
    private static final Map<String, String> TYPES = types();
    /** 실내일 가능성이 높은 유형. 원본에 실내 여부가 없어 유형으로 짐작한다. */
    private static final List<String> INDOOR_TYPES = List.of("14", "38", "39");

    private final ChatPlaceRepository placeRepository;
    private final TripRepository tripRepository;
    private final BudgetRepository budgetRepository;
    private final AttractionDescriptionService descriptionService;
    private final ChatWeatherService weatherService;
    private final ChatHelp help;
    private final ObjectMapper objectMapper;
    private final List<ToolDefinition> definitions;

    ChatTools(
            ChatPlaceRepository placeRepository,
            TripRepository tripRepository,
            BudgetRepository budgetRepository,
            AttractionDescriptionService descriptionService,
            ChatWeatherService weatherService,
            ChatHelp help,
            ObjectMapper objectMapper) {
        this.placeRepository = placeRepository;
        this.tripRepository = tripRepository;
        this.budgetRepository = budgetRepository;
        this.descriptionService = descriptionService;
        this.weatherService = weatherService;
        this.help = help;
        this.objectMapper = objectMapper;
        this.definitions = createDefinitions();
    }

    private static Map<String, String> types() {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("관광지", "12");
        types.put("문화시설", "14");
        types.put("여행코스", "25");
        types.put("레포츠", "28");
        types.put("숙박", "32");
        types.put("쇼핑", "38");
        types.put("음식점", "39");
        return types;
    }

    List<ToolDefinition> definitions() {
        return definitions;
    }

    private List<ToolDefinition> createDefinitions() {
        Map<String, Object> region = string("시도 또는 시군구. 예: 제주, 강원 강릉, 전주시. 생략하면 고른 여행의 지역");
        Map<String, Object> date = string("YYYY-MM-DD");
        return List.of(
                definition("search_places", "앱에 있는 장소를 찾는다. 축제는 나오지 않는다(search_festivals 사용).", List.of(),
                        Map.of("region", region,
                                "keyword", string("이름이나 주소에 들어가는 낱말 하나"),
                                "types", Map.of("type", "array", "items",
                                        Map.of("type", "string", "enum", List.copyOf(TYPES.keySet()))),
                                "indoor", Map.of("type", "boolean", "description", "비나 더위를 피할 실내 위주"),
                                "near_place_id", string("이 장소에서 가까운 순으로 찾는다. 앞에서 받은 장소 id"),
                                "exclude_previous", Map.of("type", "boolean", "description",
                                        "이 대화에서 이미 추천한 곳을 뺀다. 사용자가 다른 곳을 원하면 true"))),
                definition("search_festivals",
                        "기간이 겹치는 축제와 행사를 찾는다. 끝난 축제는 나오지 않는다. 여행을 골랐으면 여행 기간 안에서만 찾는다.", List.of(),
                        Map.of("region", region, "start_date", date, "end_date", date,
                                "keyword", string("이름이나 주소에 들어가는 낱말 하나"))),
                definition("get_weather",
                        "날짜별 일기예보. 오늘부터 약 10일까지만 있다. 날짜를 생략하면 여행 기간 또는 오늘부터 3일.", List.of(),
                        Map.of("region", region, "start_date", date, "end_date", date,
                                "place_id", string("이 장소의 날씨. 앞에서 받은 장소 id"))),
                definition("get_trip_summary", "고른 여행의 지역, 기간, 담은 장소, 예산과 남은 금액.", List.of(), Map.of()),
                definition("get_place_details",
                        "장소의 소개 글. 추천 이유를 쓸 때 꼭 필요한 곳만 조회한다. 질문 하나에 " + MAX_DETAILS + "번까지.",
                        List.of("place_id"), Map.of("place_id", string("앞에서 받은 장소 id"))),
                definition("get_app_help", "이 앱의 사용 방법.", List.of("topic"),
                        Map.of("topic", Map.of("type", "string", "enum", help.topics()))));
    }

    private static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }

    private ToolDefinition definition(
            String name, String description, List<String> required, Map<String, Object> properties) {
        return ToolDefinition.builder().name(name).description(description)
                .inputSchema(json(Map.of(
                        "type", "object",
                        "additionalProperties", false,
                        "required", required,
                        "properties", properties)))
                .build();
    }

    private String json(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    Session open(ChatContext context) {
        return new Session(context);
    }

    enum Notice { WEATHER_UNAVAILABLE, WEATHER_OUT_OF_RANGE, EVENT_PERIOD_UNKNOWN, PLACES_REMOVED }

    enum Source { KTO_TOURAPI, KMA_SHORT_TERM, KMA_MID_TERM }

    /** 질문 하나의 도구 실행. 모델에 보여 준 장소, 쓴 출처, 알릴 일을 모은다. */
    final class Session {
        private final ChatContext context;
        private final List<RegionRecord> regions = tripRepository.listRegions();
        private final Set<Long> knownPlaces;
        private final Set<Notice> notices = EnumSet.noneOf(Notice.class);
        private final Map<Source, Instant> sources = new LinkedHashMap<>();
        private int details;

        private Session(ChatContext context) {
            this.context = context;
            this.knownPlaces = new HashSet<>(context.previousPlaces().keySet());
        }

        /** 이 대화에서 서버가 모델에 알려 준 장소인지. 여기 없는 ID는 카드가 될 수 없다. */
        boolean knows(long placeId) {
            return knownPlaces.contains(placeId);
        }

        Set<Notice> notices() {
            return notices;
        }

        /** 쓴 출처와 예보 발표 시각(관광정보는 null). */
        Map<Source, Instant> sources() {
            return sources;
        }

        String tripRegionName() {
            RegionRecord region = tripRegion();
            return region == null ? null : region.name();
        }

        private RegionRecord tripRegion() {
            if (context.trip() == null || context.trip().regionId() == null) {
                return null;
            }
            return regions.stream().filter(region -> region.id() == context.trip().regionId())
                    .findFirst().orElse(null);
        }

        /** 잘못된 이름이나 인자는 모델이 고쳐 부르도록 오류로 돌려준다. */
        String run(String name, String arguments) {
            JsonNode input;
            try {
                input = objectMapper.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
            } catch (JacksonException exception) {
                return error("인자가 올바른 JSON이 아니다.");
            }
            if (!input.isObject()) {
                return error("인자는 JSON 객체여야 한다.");
            }
            try {
                return switch (name) {
                    case "search_places" -> searchPlaces(input);
                    case "search_festivals" -> searchFestivals(input);
                    case "get_weather" -> weather(input);
                    case "get_trip_summary" -> tripSummary();
                    case "get_place_details" -> placeDetails(input);
                    case "get_app_help" -> appHelp(input);
                    default -> error("없는 도구다.");
                };
            } catch (InvalidArgument exception) {
                return error(exception.getMessage());
            } catch (RuntimeException exception) {
                // 도구 하나가 실패해도 나머지로 답한다. 모델이 지어낸 이름과 인자는 로그에 남기지 않는다.
                LOGGER.warn("Chat tool failed: {}", exception.getClass().getName());
                if ("get_weather".equals(name)) {
                    notices.add(Notice.WEATHER_UNAVAILABLE);
                }
                return error("지금은 조회할 수 없다.");
            }
        }

        private String searchPlaces(JsonNode input) {
            ChatPlaceRecord near = input.hasNonNull("near_place_id") ? place(input, "near_place_id") : null;
            if (near != null && near.latitude() == null) {
                throw new InvalidArgument("그 장소는 좌표가 없다. region으로 찾아라.");
            }
            boolean indoor = input.path("indoor").asBoolean(false);
            String keyword = text(input, "keyword");
            ChatRegions.Area area = near != null ? new ChatRegions.Area(null, null) : area(input);
            if (near == null && area.region() == null && area.district() == null && keyword == null) {
                throw new InvalidArgument("지역이 필요하다. 사용자에게 어느 지역인지 물어봐라.");
            }
            Set<Long> excluded = new LinkedHashSet<>();
            if (input.path("exclude_previous").asBoolean(false)) {
                excluded.addAll(context.previousPlaces().keySet());
            }
            if (near != null) {
                excluded.add(near.id());
            }
            List<ChatPlaceRecord> places = placeRepository.searchPlaces(new PlaceFilter(
                    area.region() == null ? null : area.region().id(), area.district(), keyword,
                    contentTypes(input, indoor),
                    near == null ? null : new Point(near.latitude(), near.longitude()), NEAR_RADIUS_METERS,
                    excluded, context.seed(), MAX_PLACES));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("places", describe(places, near));
            if (indoor) {
                result.put("note", "실내 여부는 장소 유형으로 짐작한 것이다. 방문 전에 확인하라고 말한다.");
            }
            return json(result);
        }

        private List<String> contentTypes(JsonNode input, boolean indoor) {
            List<String> types = new ArrayList<>();
            for (JsonNode type : input.path("types")) {
                String code = TYPES.get(type.asString(""));
                if (code == null) {
                    throw new InvalidArgument("types에 없는 유형이다.");
                }
                types.add(code);
            }
            if (!indoor) {
                return types;
            }
            List<String> indoorTypes =
                    types.isEmpty() ? INDOOR_TYPES : types.stream().filter(INDOOR_TYPES::contains).toList();
            if (indoorTypes.isEmpty()) {
                throw new InvalidArgument("indoor와 함께 쓸 수 있는 유형은 문화시설, 쇼핑, 음식점이다.");
            }
            return indoorTypes;
        }

        private String searchFestivals(JsonNode input) {
            LocalDate from = later(date(input, "start_date"), context.eventFrom());
            LocalDate to = earlier(date(input, "end_date"), context.eventTo());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("from", from.toString());
            putIfPresent(result, "to", to);
            if (to != null && to.isBefore(from)) {
                result.put("festivals", List.of());
                result.put("note", "물어본 기간이 이미 지났거나 고른 여행 기간과 겹치지 않는다.");
                return json(result);
            }
            ChatRegions.Area area = area(input);
            Long regionId = area.region() == null ? null : area.region().id();
            String keyword = text(input, "keyword");
            result.put("festivals", describe(placeRepository.searchFestivals(
                    regionId, area.district(), keyword, from, to, MAX_FESTIVALS), null));
            List<ChatPlaceRecord> unknown = placeRepository.searchFestivalsWithUnknownPeriod(
                    regionId, area.district(), keyword, context.today(), MAX_UNKNOWN_FESTIVALS);
            if (!unknown.isEmpty()) {
                result.put("period_unknown", describe(unknown, null));
                result.put("note", "period_unknown은 기간을 모르는 축제다. 추천한다면 기간 확인이 필요하다고 꼭 말한다.");
            }
            return json(result);
        }

        private String weather(JsonNode input) {
            LocalDate start = date(input, "start_date");
            LocalDate end = date(input, "end_date");
            if (start == null && end == null) {
                boolean upcomingTrip = context.trip() != null && !context.trip().endDate().isBefore(context.today());
                start = upcomingTrip ? context.eventFrom() : context.today();
                end = upcomingTrip ? context.trip().endDate() : start.plusDays(2);
            }
            start = start == null ? end : start;
            end = end == null ? start : end;
            if (end.isBefore(start)) {
                throw new InvalidArgument("end_date가 start_date보다 빠르다.");
            }
            // 예보가 있을 수 있는 날보다 하루 길게 잘라, 예보가 없는 날이 있다는 사실은 남긴다.
            end = earlier(end, start.plusDays(ChatWeatherService.MAX_FORECAST_DAYS + 1L));
            WeatherTarget target = weatherTarget(input);
            Forecast forecast = weatherService.forecast(target.location(), start, end, context.remaining());
            List<Map<String, Object>> days = new ArrayList<>();
            for (Day day : forecast.days()) {
                sources.merge(
                        day.source() == ChatWeatherService.Source.SHORT_TERM
                                ? Source.KMA_SHORT_TERM : Source.KMA_MID_TERM,
                        day.issuedAt(), (a, b) -> a.isAfter(b) ? a : b);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("date", day.date().toString());
                putIfPresent(row, "summary", day.summary());
                putIfPresent(row, "min_celsius", day.minTemperature());
                putIfPresent(row, "max_celsius", day.maxTemperature());
                putIfPresent(row, "max_rain_probability", day.rainProbability());
                putIfPresent(row, "rain_hours", day.rainHours());
                row.put("issued_at", ISSUED.format(day.issuedAt()));
                days.add(row);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("location", target.label());
            result.put("days", days);
            if (!forecast.unavailable().isEmpty()) {
                notices.add(Notice.WEATHER_UNAVAILABLE);
                result.put("unavailable_dates", forecast.unavailable().stream().map(LocalDate::toString).toList());
                result.put("unavailable_note", "지금 예보를 읽지 못했다. 날씨를 지어내지 말고 확인하지 못했다고 말한다.");
            }
            if (!forecast.outOfRange().isEmpty()) {
                notices.add(Notice.WEATHER_OUT_OF_RANGE);
                result.put("no_forecast_dates", forecast.outOfRange().stream().map(LocalDate::toString).toList());
                result.put("no_forecast_note", "이 날짜는 예보가 없다. 날씨를 지어내지 말고 예보가 없다고 말한다.");
            }
            return json(result);
        }

        private WeatherTarget weatherTarget(JsonNode input) {
            if (input.hasNonNull("place_id")) {
                ChatPlaceRecord place = place(input, "place_id");
                ChatRegions.City city = ChatRegions.nearestCity(
                                place.regionCode(), place.latitude(), place.longitude(), place.address())
                        .orElseThrow(() -> new InvalidArgument("그 지역의 예보 지점을 모른다."));
                return new WeatherTarget(place.name(), place.latitude() == null
                        ? new Location(city.latitude(), city.longitude(), city)
                        : new Location(place.latitude(), place.longitude(), city));
            }
            ChatRegions.Area area = area(input);
            if (area.district() != null) {
                Optional<AreaCenter> center = placeRepository.findCenter(
                        area.region() == null ? null : area.region().id(), area.district());
                Optional<ChatRegions.City> city = center.flatMap(found -> ChatRegions.nearestCity(
                        found.regionCode(), found.latitude(), found.longitude(), found.address()));
                if (city.isPresent()) {
                    return new WeatherTarget(area.district(),
                            new Location(center.get().latitude(), center.get().longitude(), city.get()));
                }
            }
            if (area.region() == null) {
                throw new InvalidArgument("지역을 찾지 못했다. 시도나 시군구 이름을 쓰거나 사용자에게 물어봐라.");
            }
            ChatRegions.City city = ChatRegions.nearestCity(area.region().code(), null, null, null)
                    .orElseThrow(() -> new InvalidArgument("그 지역의 예보 지점을 모른다."));
            return new WeatherTarget(area.region().name() + "(" + city.name() + " 기준)",
                    new Location(city.latitude(), city.longitude(), city));
        }

        private String tripSummary() {
            TripRecord trip = context.trip();
            if (trip == null) {
                return error("고른 여행이 없다. 지역과 날짜를 사용자에게 물어봐라.");
            }
            List<TripPlaceRecord> saved = tripRepository.listTripPlaces(trip.id());
            List<Map<String, Object>> places = new ArrayList<>();
            for (TripPlaceRecord place : saved.subList(0, Math.min(saved.size(), MAX_SAVED_PLACES))) {
                Map<String, Object> row = new LinkedHashMap<>();
                if (place.attractionId() != null) {
                    knownPlaces.add(place.attractionId());
                    row.put("id", Long.toString(place.attractionId()));
                }
                row.put("name", place.name());
                places.add(row);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("region", tripRegionName());
            result.put("start_date", trip.startDate().toString());
            result.put("end_date", trip.endDate().toString());
            result.put("saved_place_count", saved.size());
            result.put("saved_places", places);
            result.put("budget_won", trip.budget());
            result.put("remaining_won", trip.budget() == null
                    ? null : BudgetMath.remaining(trip.budget(), budgetRepository.sumSpent(trip.id())));
            return json(result);
        }

        private String placeDetails(JsonNode input) {
            ChatPlaceRecord place = place(input, "place_id");
            if (++details > MAX_DETAILS) {
                throw new InvalidArgument("소개는 질문 하나에 " + MAX_DETAILS + "번까지만 조회할 수 있다.");
            }
            Duration remaining = context.remaining().get();
            Map<String, Object> result = describe(List.of(place), null).get(0);
            result.put("description", descriptionService
                    .find(place.id(), remaining.compareTo(DETAIL_TIMEOUT) < 0 ? remaining : DETAIL_TIMEOUT)
                    .map(text -> ChatText.truncate(text, MAX_DESCRIPTION))
                    .orElse(null));
            return json(result);
        }

        private String appHelp(JsonNode input) {
            String text = help.find(input.path("topic").asString(""));
            return json(text == null
                    ? Map.of("topics", help.topics(), "note", "topic에 이 중 하나를 넣어 다시 부른다. 여기 없으면 앱에 없는 기능이다.")
                    : Map.of("help", text));
        }

        private List<Map<String, Object>> describe(List<ChatPlaceRecord> places, ChatPlaceRecord near) {
            if (!places.isEmpty()) {
                sources.putIfAbsent(Source.KTO_TOURAPI, null);
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (ChatPlaceRecord place : places) {
                knownPlaces.add(place.id());
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", Long.toString(place.id()));
                row.put("name", place.name());
                putIfPresent(row, "type", place.isFestival() ? "축제" : place.typeName());
                row.put("region", place.regionName());
                putIfPresent(row, "address", place.address());
                if (place.isFestival()) {
                    putIfPresent(row, "event_start", place.eventStartDate());
                    putIfPresent(row, "event_end", place.eventEndDate());
                }
                if (near != null && place.latitude() != null) {
                    row.put("distance_km", Math.round(distanceKm(near, place) * 10) / 10.0);
                }
                rows.add(row);
            }
            return rows;
        }

        private ChatRegions.Area area(JsonNode input) {
            ChatRegions.Area area = ChatRegions.resolve(text(input, "region"), regions);
            return area.region() == null && area.district() == null
                    ? new ChatRegions.Area(tripRegion(), null) : area;
        }

        private ChatPlaceRecord place(JsonNode input, String field) {
            Long id = RequestValues.parseIdOrNull(input.get(field));
            if (id == null || !knows(id)) {
                throw new InvalidArgument(field + "는 앞에서 받은 장소 id여야 한다.");
            }
            return placeRepository.findActive(List.of(id)).stream().findFirst()
                    .orElseThrow(() -> new InvalidArgument("지금은 제공하지 않는 장소다."));
        }
    }

    private record WeatherTarget(String label, Location location) {
    }

    private static final class InvalidArgument extends RuntimeException {
        private InvalidArgument(String message) {
            super(message, null, false, false);
        }
    }

    private String error(String message) {
        return json(Map.of("error", message));
    }

    private static String text(JsonNode input, String field) {
        JsonNode value = input.path(field);
        if (!value.isString() || value.asString().isBlank()) {
            return null;
        }
        String text = value.asString().strip();
        if (text.length() > MAX_ARGUMENT_LENGTH) {
            throw new InvalidArgument(field + " 값이 너무 길다.");
        }
        return text;
    }

    private static LocalDate date(JsonNode input, String field) {
        if (!input.hasNonNull(field)) {
            return null;
        }
        LocalDate date = RequestValues.parseDateOrNull(input.get(field));
        if (date == null) {
            throw new InvalidArgument(field + "는 YYYY-MM-DD여야 한다.");
        }
        return date;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a == null || a.isBefore(b) ? b : a;
    }

    private static LocalDate earlier(LocalDate a, LocalDate b) {
        return a == null ? b : b == null || a.isBefore(b) ? a : b;
    }

    private static void putIfPresent(Map<String, Object> row, String key, Object value) {
        if (value != null) {
            row.put(key, value instanceof LocalDate ? value.toString() : value);
        }
    }

    private static double distanceKm(ChatPlaceRecord a, ChatPlaceRecord b) {
        double latitude = Math.toRadians(b.latitude() - a.latitude());
        double longitude = Math.toRadians(b.longitude() - a.longitude());
        double h = Math.pow(Math.sin(latitude / 2), 2) + Math.cos(Math.toRadians(a.latitude()))
                * Math.cos(Math.toRadians(b.latitude())) * Math.pow(Math.sin(longitude / 2), 2);
        return 2 * 6371 * Math.asin(Math.sqrt(h));
    }
}
