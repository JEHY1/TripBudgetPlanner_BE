package com.ssafy.planner.external;

import com.ssafy.planner.config.KmaProperties;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 기상청 단기예보(getVilageFcst)와 중기예보(getMidLandFcst, getMidTa) 조회.
 * 요청 URL에 서비스 키가 있으므로 URL과 응답 본문을 예외나 로그에 넣지 않는다.
 */
public class KmaForecastClient {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmm");
    private static final int ROWS = 1000;
    private static final int MAX_PAGES = 3;
    private static final String NO_DATA = "03";
    /** 인증, 활용신청, 한도 오류. */
    private static final Set<String> PERSISTENT_CODES = Set.of("20", "21", "22", "30", "31", "32", "33");
    private static final Pattern XML_CODE =
            Pattern.compile("<(?:returnReasonCode|resultCode)>\\s*(\\d+)\\s*</");

    private final HttpClient httpClient;
    private final KmaProperties properties;
    private final ObjectMapper objectMapper;

    public KmaForecastClient(HttpClient httpClient, KmaProperties properties, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public boolean available() {
        return properties.hasServiceKey();
    }

    public record ShortTermItem(String date, String time, String category, String value) {
    }

    /** 발표 시각의 격자 예보 전체. 아직 발표되지 않았으면 빈 목록. */
    public List<ShortTermItem> shortTerm(LocalDateTime issuedAt, int nx, int ny, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        List<ShortTermItem> result = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("numOfRows", Integer.toString(ROWS));
            params.put("pageNo", Integer.toString(page));
            params.put("dataType", "JSON");
            params.put("base_date", DATE.format(issuedAt));
            params.put("base_time", TIME.format(issuedAt));
            params.put("nx", Integer.toString(nx));
            params.put("ny", Integer.toString(ny));
            JsonNode body = call(properties.shortTermBaseUrl(), "getVilageFcst", params,
                    Duration.ofNanos(deadline - System.nanoTime()));
            for (JsonNode item : items(body)) {
                result.add(new ShortTermItem(
                        item.path("fcstDate").asString(""),
                        item.path("fcstTime").asString(""),
                        item.path("category").asString(""),
                        item.path("fcstValue").asString("")));
            }
            if (page * ROWS >= body.path("totalCount").asInt(0)) {
                break;
            }
        }
        return result;
    }

    /** 중기육상예보(하늘, 강수확률) 한 건. 없으면 null. */
    public JsonNode midLand(LocalDateTime issuedAt, String regionId, Duration timeout) {
        return mid("getMidLandFcst", issuedAt, regionId, timeout);
    }

    /** 중기기온예보 한 건. 없으면 null. */
    public JsonNode midTemperature(LocalDateTime issuedAt, String regionId, Duration timeout) {
        return mid("getMidTa", issuedAt, regionId, timeout);
    }

    private JsonNode mid(String operation, LocalDateTime issuedAt, String regionId, Duration timeout) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("numOfRows", "10");
        params.put("pageNo", "1");
        params.put("dataType", "JSON");
        params.put("regId", regionId);
        params.put("tmFc", DATE.format(issuedAt) + TIME.format(issuedAt));
        List<JsonNode> items = items(call(properties.midTermBaseUrl(), operation, params, timeout));
        return items.isEmpty() ? null : items.get(0);
    }

    private JsonNode call(String baseUrl, String operation, Map<String, String> params, Duration timeout) {
        Duration limit = timeout.compareTo(properties.readTimeout()) < 0 ? timeout : properties.readTimeout();
        if (limit.toMillis() < 1) {
            throw new KmaException("TIMEOUT", false);
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(
                    HttpRequest.newBuilder(uri(baseUrl, operation, params)).timeout(limit)
                            .header("Accept", "application/json").GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new KmaException("IO_" + exception.getClass().getSimpleName(), false);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new KmaException("INTERRUPTED", false);
        }
        int status = response.statusCode();
        if (status != 200) {
            throw new KmaException("HTTP_" + status, status == 401 || status == 403 || status == 429);
        }
        String body = response.body() == null ? "" : response.body().strip();
        if (body.startsWith("<")) {
            Matcher matcher = XML_CODE.matcher(body);
            throw failure(matcher.find() ? matcher.group(1) : "UNKNOWN");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body).path("response");
        } catch (JacksonException exception) {
            throw new KmaException("INVALID_JSON", false);
        }
        String code = root.path("header").path("resultCode").asString("");
        if (NO_DATA.equals(twoDigits(code))) {
            return objectMapper.createObjectNode();
        }
        if (!"00".equals(twoDigits(code))) {
            throw failure(code.isEmpty() ? "MISSING_RESULT_CODE" : code);
        }
        return root.path("body");
    }

    private static KmaException failure(String code) {
        String normalized = twoDigits(code);
        return new KmaException(normalized, PERSISTENT_CODES.contains(normalized));
    }

    private static String twoDigits(String code) {
        if (!code.matches("\\d+")) {
            return code;
        }
        return code.length() >= 2 ? code.substring(code.length() - 2) : "0" + code;
    }

    private static List<JsonNode> items(JsonNode body) {
        JsonNode item = body.path("items").path("item");
        List<JsonNode> items = new ArrayList<>();
        if (item.isArray()) {
            item.forEach(items::add);
        } else if (item.isObject()) {
            items.add(item);
        }
        return items;
    }

    private URI uri(String baseUrl, String operation, Map<String, String> params) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String key = properties.serviceKey().strip();
        // 공공데이터포털의 "Encoding" 키(이미 %인코딩됨)는 그대로, "Decoding" 키는 인코딩해서 보낸다.
        StringBuilder url = new StringBuilder(base).append('/').append(operation)
                .append("?serviceKey=").append(key.contains("%") ? key : encode(key));
        params.forEach((name, value) -> url.append('&').append(name).append('=').append(encode(value)));
        return URI.create(url.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
