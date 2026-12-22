package com.ssafy.planner.external;

import com.ssafy.planner.config.TourApiProperties;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
 * KorService2 REST(JSON) 클라이언트. 요청마다 HTTP 호출 한 번만 하고, 실패는 종류를 나눠
 * {@link TourApiException}으로 던진다. 요청 URL에는 서비스 키가 들어가므로 URL·응답 본문을 예외 메시지나 로그에 넣지 않는다.
 */
public class HttpTourApiClient implements TourApiClient {
    /** 공공데이터포털/제공기관 오류 코드 중 이번 실행을 멈춰야 하는 것(인증·키·한도). */
    private static final Set<String> ABORT_CODES = Set.of("20", "21", "22", "30", "31", "32", "33");
    /** 일시 오류로 보고 재시도하는 코드. */
    private static final Set<String> RETRYABLE_CODES = Set.of("01", "02", "04", "05", "99");
    private static final String NO_DATA = "03";
    private static final Set<String> FEE_ITEMS = Set.of("입장료", "관람료", "시설이용료");
    private static final Pattern XML_REASON = Pattern.compile("<returnReasonCode>\\s*(\\d+)\\s*</returnReasonCode>");
    private static final Pattern XML_RESULT = Pattern.compile("<resultCode>\\s*(\\d+)\\s*</resultCode>");

    private final HttpClient httpClient;
    private final TourApiProperties properties;
    private final ObjectMapper objectMapper;

    public HttpTourApiClient(HttpClient httpClient, TourApiProperties properties, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<TourApiRegion> fetchSidoRegions() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("numOfRows", "100");
        params.put("pageNo", "1");
        params.put("lDongListYn", "N");
        JsonNode body = call("ldongCode2", params);
        List<TourApiRegion> regions = new ArrayList<>();
        for (JsonNode item : items(body)) {
            String code = text(item, "code");
            String name = text(item, "name");
            if (code != null && name != null) {
                regions.add(new TourApiRegion(code, name));
            }
        }
        return regions;
    }

    @Override
    public TourApiPage fetchSyncPage(SyncPageQuery query) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("numOfRows", Integer.toString(query.numOfRows()));
        params.put("pageNo", Integer.toString(query.pageNo()));
        params.put("arrange", query.arrange());
        if (query.contentTypeId() != null) {
            params.put("contentTypeId", query.contentTypeId());
        }
        if (query.lDongRegnCd() != null) {
            params.put("lDongRegnCd", query.lDongRegnCd());
        }
        if (query.modifiedDate() != null) {
            params.put("modifiedtime", query.modifiedDate());
        }
        if (query.showflag() != null) {
            params.put("showflag", query.showflag());
        }
        JsonNode body = call("areaBasedSyncList2", params);
        List<TourApiItem> items = new ArrayList<>();
        for (JsonNode item : items(body)) {
            items.add(new TourApiItem(
                    text(item, "contentid"),
                    text(item, "contenttypeid"),
                    text(item, "title"),
                    text(item, "addr1"),
                    text(item, "addr2"),
                    text(item, "firstimage"),
                    text(item, "lDongRegnCd"),
                    text(item, "showflag"),
                    text(item, "modifiedtime"),
                    text(item, "mapx"),
                    text(item, "mapy")));
        }
        return new TourApiPage(
                items,
                intValue(body, "pageNo", query.pageNo()),
                intValue(body, "numOfRows", query.numOfRows()),
                intValue(body, "totalCount", items.size()));
    }

    @Override
    public TourApiFestivalPage fetchFestivalPage(String eventStartDate, int pageNo, int numOfRows) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("numOfRows", Integer.toString(numOfRows));
        params.put("pageNo", Integer.toString(pageNo));
        params.put("arrange", "A");
        params.put("eventStartDate", eventStartDate);
        JsonNode body = call("searchFestival2", params);
        List<TourApiFestival> items = new ArrayList<>();
        for (JsonNode item : items(body)) {
            items.add(new TourApiFestival(
                    text(item, "contentid"), text(item, "eventstartdate"), text(item, "eventenddate")));
        }
        return new TourApiFestivalPage(items, intValue(body, "totalCount", items.size()));
    }

    @Override
    public String fetchOverview(String contentId, Duration timeout) {
        JsonNode body = call("detailCommon2", Map.of("contentId", contentId), timeout);
        List<JsonNode> items = items(body);
        return items.isEmpty() ? null : requiredText(items.get(0), "overview");
    }

    @Override
    public List<TourApiFee> fetchFees(String contentId, String contentTypeId, Duration timeout) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("contentId", contentId);
        params.put("contentTypeId", contentTypeId);
        List<TourApiFee> fees = new ArrayList<>();
        switch (contentTypeId) {
            case "12" -> {
                params.put("numOfRows", "50");
                for (JsonNode item : items(call("detailInfo2", params, timeout))) {
                    String name = requiredText(item, "infoname");
                    if (name == null || !FEE_ITEMS.contains(name.replaceAll("\\s", ""))) {
                        continue;
                    }
                    String text = requiredText(item, "infotext");
                    if (text != null) {
                        fees.add(new TourApiFee(name.replaceAll("\\s", ""), text));
                    }
                }
            }
            case "14", "15" -> {
                String field = contentTypeId.equals("14") ? "usefee" : "usetimefestival";
                for (JsonNode item : items(call("detailIntro2", params, timeout))) {
                    String text = requiredText(item, field);
                    if (text != null) {
                        fees.add(new TourApiFee(null, text));
                    }
                }
            }
            default -> throw new IllegalArgumentException("No fee text for content type " + contentTypeId);
        }
        return fees;
    }

    private JsonNode call(String operation, Map<String, String> params) {
        return call(operation, params, properties.getReadTimeout());
    }

    /** 오퍼레이션을 호출하고 정상 응답의 `response.body` 노드를 돌려준다. 데이터 없음(03)은 빈 body로 본다. */
    private JsonNode call(String operation, Map<String, String> params, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(uri(operation, params))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new TourApiException(TourApiException.Kind.RETRYABLE, "IO_" + exception.getClass().getSimpleName());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TourApiException(TourApiException.Kind.ABORT_RUN, "INTERRUPTED");
        }
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body().strip();
        if (status == 429 || status >= 500) {
            throw new TourApiException(TourApiException.Kind.RETRYABLE, "HTTP_" + status);
        }
        if (status == 401 || status == 403) {
            throw new TourApiException(TourApiException.Kind.ABORT_RUN, "HTTP_" + status);
        }
        if (body.startsWith("<")) {
            // 공공데이터포털 게이트웨이 오류는 _type=json이어도 XML로 온다.
            throw classify(xmlCode(body));
        }
        if (status >= 400) {
            throw new TourApiException(TourApiException.Kind.NON_RETRYABLE, "HTTP_" + status);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (JacksonException exception) {
            throw new TourApiException(TourApiException.Kind.RETRYABLE, "INVALID_JSON");
        }
        JsonNode responseNode = root.path("response");
        String resultCode = text(responseNode.path("header"), "resultCode");
        if (resultCode == null) {
            throw new TourApiException(TourApiException.Kind.RETRYABLE, "MISSING_RESULT_CODE");
        }
        String code = resultCode.length() > 2 ? resultCode.substring(resultCode.length() - 2) : resultCode;
        if (NO_DATA.equals(code)) {
            return objectMapper.createObjectNode();
        }
        if (!"00".equals(code)) {
            throw classify(code);
        }
        return responseNode.path("body");
    }

    private URI uri(String operation, Map<String, String> params) {
        String base = properties.getBaseUrl().endsWith("/")
                ? properties.getBaseUrl().substring(0, properties.getBaseUrl().length() - 1)
                : properties.getBaseUrl();
        String key = properties.getServiceKey().strip();
        // 공공데이터포털의 "Encoding" 키(이미 %인코딩됨)는 그대로, "Decoding" 키는 인코딩해서 보낸다.
        String encodedKey = key.contains("%") ? key : encode(key);
        StringBuilder url = new StringBuilder(base).append('/').append(operation)
                .append("?serviceKey=").append(encodedKey)
                .append("&MobileOS=ETC")
                .append("&MobileApp=").append(encode(properties.getMobileApp()))
                .append("&_type=json");
        params.forEach((name, value) -> url.append('&').append(name).append('=').append(encode(value)));
        return URI.create(url.toString());
    }

    static TourApiException classify(String code) {
        if (code == null) {
            return new TourApiException(TourApiException.Kind.RETRYABLE, "UNKNOWN");
        }
        if (ABORT_CODES.contains(code)) {
            return new TourApiException(TourApiException.Kind.ABORT_RUN, code);
        }
        if (RETRYABLE_CODES.contains(code)) {
            return new TourApiException(TourApiException.Kind.RETRYABLE, code);
        }
        return new TourApiException(TourApiException.Kind.NON_RETRYABLE, code);
    }

    private static String xmlCode(String body) {
        Matcher reason = XML_REASON.matcher(body);
        if (reason.find()) {
            return twoDigits(reason.group(1));
        }
        Matcher result = XML_RESULT.matcher(body);
        return result.find() ? twoDigits(result.group(1)) : null;
    }

    private static String twoDigits(String code) {
        return code.length() >= 2 ? code.substring(code.length() - 2) : "0" + code;
    }

    /** `body.items.item`은 여러 건이면 배열, 한 건이면 객체, 없으면 빈 문자열로 온다. */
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

    /** 한 장소의 글. 배열이나 객체면 글이 없다고 보지 않고 실패로 알린다. */
    private static String requiredText(JsonNode node, String field) {
        if (node.path(field).isContainer()) {
            throw new TourApiException(TourApiException.Kind.NON_RETRYABLE, TourApiException.UNEXPECTED_FIELD);
        }
        return text(node, field);
    }

    /** 배열이나 객체는 빈 값으로 본다. 목록의 한 칸 때문에 동기화 전체가 멈추지 않게 한다. */
    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isValueNode() || value.isNull()) {
            return null;
        }
        String text = value.asString().strip();
        return text.isEmpty() ? null : text;
    }

    private static int intValue(JsonNode node, String field, int fallback) {
        if (node.path(field).isContainer()) {
            throw new TourApiException(TourApiException.Kind.RETRYABLE, TourApiException.UNEXPECTED_FIELD);
        }
        String text = text(node, field);
        if (text == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
