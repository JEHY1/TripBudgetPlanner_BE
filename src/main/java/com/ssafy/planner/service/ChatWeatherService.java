package com.ssafy.planner.service;

import com.ssafy.planner.external.KmaException;
import com.ssafy.planner.external.KmaForecastClient;
import com.ssafy.planner.external.KmaForecastClient.ShortTermItem;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 날짜별 날씨. 가까운 날은 단기예보, 그 뒤는 중기예보에서 읽고 둘 다 없는 날은 예보가 없다고 돌려준다(지어내지 않는다).
 * 같은 지점과 발표 시각의 예보는 한 번만 받아 메모리에 둔다.
 */
@Service
public class ChatWeatherService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatWeatherService.class);
    /** 오늘부터 예보가 있을 수 있는 마지막 날까지의 일수. */
    static final int MAX_FORECAST_DAYS = 10;
    private static final int[] SHORT_ISSUE_HOURS = {23, 20, 17, 14, 11, 8, 5, 2};
    /** 발표 시각 뒤 API에 올라올 때까지의 여유. */
    private static final Duration SHORT_DELAY = Duration.ofMinutes(15);
    private static final Duration MID_DELAY = Duration.ofMinutes(30);
    /** 하루 예보로 보기에 충분한 시간 수. 마지막 날은 자정 한 시간만 오는 일이 있다. */
    private static final int MIN_HOURS = 4;
    private static final int CACHE_SIZE = 300;
    private static final Duration PERSISTENT_FAILURE_PAUSE = Duration.ofMinutes(10);

    private final KmaForecastClient client;
    private final Clock clock;
    private final Map<String, Object> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return size() > CACHE_SIZE;
        }
    };
    private volatile Instant pausedUntil = Instant.EPOCH;

    ChatWeatherService(KmaForecastClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    /** 날씨 조회 지점. 좌표는 단기예보 격자, city는 중기예보 구역에 쓴다. */
    record Location(double latitude, double longitude, ChatRegions.City city) {
    }

    enum Source { SHORT_TERM, MID_TERM }

    /** 값이 없으면 null. summary는 예보 문구를 그대로 옮긴 것이다. */
    record Day(
            LocalDate date, Source source, Instant issuedAt, String summary,
            Integer minTemperature, Integer maxTemperature, Integer rainProbability, String rainHours) {
    }

    /** unavailable은 예보를 읽지 못한 날, outOfRange는 예보 자체가 없는 날이다. */
    record Forecast(List<Day> days, List<LocalDate> unavailable, List<LocalDate> outOfRange) {
    }

    /** 키가 있고 인증이나 한도 오류로 잠시 멈춘 상태가 아닌지. */
    public boolean available() {
        return client.available() && !clock.instant().isBefore(pausedUntil);
    }

    Forecast forecast(Location location, LocalDate start, LocalDate end, Supplier<Duration> remaining) {
        LocalDate today = LocalDate.now(clock);
        List<Day> days = new ArrayList<>();
        List<LocalDate> unavailable = new ArrayList<>();
        List<LocalDate> outOfRange = new ArrayList<>();
        Reader reader = new Reader(location, remaining);
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            if (date.isBefore(today) || date.isAfter(today.plusDays(MAX_FORECAST_DAYS))) {
                outOfRange.add(date);
                continue;
            }
            Day day = reader.read(date, today);
            if (day != null) {
                days.add(day);
            } else {
                (reader.failed ? unavailable : outOfRange).add(date);
            }
        }
        return new Forecast(days, unavailable, outOfRange);
    }

    /** 질문 하나에서 쓰는 지연 조회. 필요한 예보만 한 번씩 읽는다. */
    private final class Reader {
        private final Location location;
        private final Supplier<Duration> remaining;
        private final LocalDateTime now = LocalDateTime.now(clock);
        private Map<LocalDate, Day> shortTerm;
        private final List<Map<LocalDate, Day>> midTerm = new ArrayList<>();
        private boolean failed;

        private Reader(Location location, Supplier<Duration> remaining) {
            this.location = location;
            this.remaining = remaining;
        }

        private Day read(LocalDate date, LocalDate today) {
            if (!date.isAfter(today.plusDays(5))) {
                if (shortTerm == null) {
                    shortTerm = attempt(this::readShortTerm);
                }
                if (shortTerm.containsKey(date)) {
                    return shortTerm.get(date);
                }
            }
            // 저녁 발표에는 4일 뒤가 빠질 수 있어 바로 앞 발표까지 본다.
            for (int issue = 0; issue < 2 && date.isAfter(today.plusDays(2)); issue++) {
                if (midTerm.size() <= issue) {
                    LocalDateTime issuedAt = midIssue(now).minusHours(12L * issue);
                    midTerm.add(attempt(() -> readMidTerm(issuedAt)));
                }
                if (midTerm.get(issue).containsKey(date)) {
                    return midTerm.get(issue).get(date);
                }
            }
            return null;
        }

        private Map<LocalDate, Day> attempt(Supplier<Map<LocalDate, Day>> call) {
            if (!available()) {
                failed = true;
                return Map.of();
            }
            try {
                return call.get();
            } catch (KmaException exception) {
                failed = true;
                LOGGER.warn("KMA forecast failed: {}", exception.code());
                if (exception.persistent()) {
                    pausedUntil = clock.instant().plus(PERSISTENT_FAILURE_PAUSE);
                }
                return Map.of();
            }
        }

        private Map<LocalDate, Day> readShortTerm() {
            int[] grid = grid(location.latitude(), location.longitude());
            LocalDateTime issue = shortIssue(now);
            Map<LocalDate, Day> days = shortTerm(issue, grid);
            // 발표가 늦어 아직 없으면 바로 앞 발표를 쓴다.
            return days.isEmpty() ? shortTerm(issue.minusHours(3), grid) : days;
        }

        private Map<LocalDate, Day> shortTerm(LocalDateTime issue, int[] grid) {
            return cached("short:" + grid[0] + ":" + grid[1] + ":" + issue,
                    () -> shortDays(client.shortTerm(issue, grid[0], grid[1], remaining.get()), issue));
        }

        private Map<LocalDate, Day> readMidTerm(LocalDateTime issue) {
            ChatRegions.City city = location.city();
            JsonNode land = cached("land:" + city.land() + ":" + issue,
                    () -> client.midLand(issue, city.land(), remaining.get()));
            JsonNode temperature = cached("ta:" + city.temperature() + ":" + issue,
                    () -> client.midTemperature(issue, city.temperature(), remaining.get()));
            return midDays(land, temperature, issue);
        }
    }

    /** 빈 결과는 다음에 다시 받도록 저장하지 않는다. */
    @SuppressWarnings("unchecked")
    private <T> T cached(String key, Supplier<T> loader) {
        synchronized (cache) {
            Object value = cache.get(key);
            if (value != null) {
                return (T) value;
            }
        }
        T loaded = loader.get();
        if (loaded != null && !(loaded instanceof Map<?, ?> map && map.isEmpty())) {
            synchronized (cache) {
                cache.put(key, loaded);
            }
        }
        return loaded;
    }

    void clearCache() {
        synchronized (cache) {
            cache.clear();
        }
        pausedUntil = Instant.EPOCH;
    }

    static LocalDateTime shortIssue(LocalDateTime now) {
        LocalDateTime published = now.minus(SHORT_DELAY);
        for (int hour : SHORT_ISSUE_HOURS) {
            if (published.getHour() >= hour) {
                return published.toLocalDate().atTime(hour, 0);
            }
        }
        return published.toLocalDate().minusDays(1).atTime(23, 0);
    }

    static LocalDateTime midIssue(LocalDateTime now) {
        LocalDateTime published = now.minus(MID_DELAY);
        if (published.getHour() >= 18) {
            return published.toLocalDate().atTime(18, 0);
        }
        return published.getHour() >= 6
                ? published.toLocalDate().atTime(6, 0)
                : published.toLocalDate().minusDays(1).atTime(18, 0);
    }

    private Instant instant(LocalDateTime issue) {
        return issue.atZone(clock.getZone()).toInstant();
    }

    private Map<LocalDate, Day> shortDays(List<ShortTermItem> items, LocalDateTime issue) {
        Map<LocalDate, Map<LocalTime, Map<String, String>>> byDate = new TreeMap<>();
        for (ShortTermItem item : items) {
            if (item.date().matches("\\d{8}") && item.time().matches("([01]\\d|2[0-3])[0-5]\\d")) {
                byDate.computeIfAbsent(
                                LocalDate.parse(item.date(), DateTimeFormatter.BASIC_ISO_DATE), key -> new TreeMap<>())
                        .computeIfAbsent(
                                LocalTime.of(Integer.parseInt(item.time().substring(0, 2)), 0), key -> new TreeMap<>())
                        .put(item.category(), item.value());
            }
        }
        Map<LocalDate, Day> days = new TreeMap<>();
        byDate.forEach((date, hours) -> {
            boolean enough = hours.values().stream().filter(values -> values.containsKey("TMP")).count() >= MIN_HOURS;
            if (enough || date.equals(issue.toLocalDate())) {
                days.put(date, shortDay(date, hours, issue));
            }
        });
        return days;
    }

    private Day shortDay(LocalDate date, Map<LocalTime, Map<String, String>> hours, LocalDateTime issue) {
        Integer min = null;
        Integer max = null;
        Integer probability = null;
        int cloudy = 0;
        int overcast = 0;
        int skies = 0;
        List<String> kinds = new ArrayList<>();
        List<Integer> wet = new ArrayList<>();
        for (Map.Entry<LocalTime, Map<String, String>> hour : hours.entrySet()) {
            Map<String, String> values = hour.getValue();
            for (String category : List.of("TMP", "TMN", "TMX")) {
                Integer temperature = number(values.get(category));
                if (temperature != null && Math.abs(temperature) < 90) {
                    min = min == null ? temperature : Math.min(min, temperature);
                    max = max == null ? temperature : Math.max(max, temperature);
                }
            }
            Integer pop = number(values.get("POP"));
            if (pop != null) {
                probability = probability == null ? pop : Math.max(probability, pop);
            }
            String kind = switch (String.valueOf(values.get("PTY"))) {
                case "1" -> "비";
                case "2" -> "비 또는 눈";
                case "3" -> "눈";
                case "4" -> "소나기";
                default -> null;
            };
            if (kind != null) {
                wet.add(hour.getKey().getHour());
                if (!kinds.contains(kind)) {
                    kinds.add(kind);
                }
            }
            if (values.containsKey("SKY")) {
                skies++;
                cloudy += "3".equals(values.get("SKY")) ? 1 : 0;
                overcast += "4".equals(values.get("SKY")) ? 1 : 0;
            }
        }
        String sky = skies == 0 ? null
                : overcast * 2 >= skies ? "흐림" : (overcast + cloudy) * 2 >= skies ? "구름 많음" : "맑음";
        String summary = kinds.isEmpty() ? sky : (sky == null ? "" : sky + ", ") + String.join(", ", kinds);
        return new Day(date, Source.SHORT_TERM, instant(issue), summary, min, max, probability,
                wet.isEmpty() ? null : hourRanges(wet));
    }

    /** [9,10,11,15] → "09~12시, 15~16시". 예보가 3시간 간격인 날은 간격을 이어 붙인다. */
    private static String hourRanges(List<Integer> hours) {
        StringBuilder text = new StringBuilder();
        int from = hours.get(0);
        int previous = from;
        for (int i = 1; i <= hours.size(); i++) {
            int hour = i < hours.size() ? hours.get(i) : Integer.MAX_VALUE;
            if (hour - previous > 3) {
                text.append(text.isEmpty() ? "" : ", ").append("%02d~%02d시".formatted(from, previous + 1));
                from = hour;
            }
            previous = hour;
        }
        return text.toString();
    }

    private Map<LocalDate, Day> midDays(JsonNode land, JsonNode temperature, LocalDateTime issue) {
        Map<LocalDate, Day> days = new TreeMap<>();
        if (land == null) {
            return days;
        }
        for (int offset = 3; offset <= MAX_FORECAST_DAYS; offset++) {
            String whole = text(land, "wf" + offset);
            String morning = text(land, "wf" + offset + "Am");
            String afternoon = text(land, "wf" + offset + "Pm");
            String summary = whole != null ? whole
                    : morning == null ? afternoon
                    : afternoon == null || afternoon.equals(morning) ? morning
                    : "오전 " + morning + ", 오후 " + afternoon;
            if (summary == null) {
                continue;
            }
            Integer probability = null;
            for (String suffix : List.of("", "Am", "Pm")) {
                Integer value = number(text(land, "rnSt" + offset + suffix));
                if (value != null) {
                    probability = probability == null ? value : Math.max(probability, value);
                }
            }
            LocalDate date = issue.toLocalDate().plusDays(offset);
            days.put(date, new Day(date, Source.MID_TERM, instant(issue).truncatedTo(ChronoUnit.SECONDS), summary,
                    temperature == null ? null : number(text(temperature, "taMin" + offset)),
                    temperature == null ? null : number(text(temperature, "taMax" + offset)),
                    probability, null));
        }
        return days;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asString("").strip();
        return text.isEmpty() ? null : text;
    }

    private static Integer number(String value) {
        if (value == null) {
            return null;
        }
        try {
            return (int) Math.round(Double.parseDouble(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** 위경도를 단기예보 격자(5km, Lambert Conformal Conic)로 바꾼다. 상수는 기상청 활용가이드의 값이다. */
    static int[] grid(double latitude, double longitude) {
        double degrees = Math.PI / 180.0;
        double radius = 6371.00877 / 5.0;
        double slat1 = 30.0 * degrees;
        double slat2 = 60.0 * degrees;
        double originLongitude = 126.0 * degrees;
        double originLatitude = 38.0 * degrees;
        double sn = Math.log(Math.cos(slat1) / Math.cos(slat2))
                / Math.log(Math.tan(Math.PI * 0.25 + slat2 * 0.5) / Math.tan(Math.PI * 0.25 + slat1 * 0.5));
        double sf = Math.pow(Math.tan(Math.PI * 0.25 + slat1 * 0.5), sn) * Math.cos(slat1) / sn;
        double ro = radius * sf / Math.pow(Math.tan(Math.PI * 0.25 + originLatitude * 0.5), sn);
        double ra = radius * sf / Math.pow(Math.tan(Math.PI * 0.25 + latitude * degrees * 0.5), sn);
        double theta = longitude * degrees - originLongitude;
        theta = Math.atan2(Math.sin(theta), Math.cos(theta)) * sn;
        return new int[] {
            (int) Math.floor(ra * Math.sin(theta) + 43 + 0.5),
            (int) Math.floor(ro - ra * Math.cos(theta) + 136 + 0.5)
        };
    }
}
