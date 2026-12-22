package com.ssafy.planner.external;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.external.TransportApiException.Kind;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.model.TransportTrip;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** TAGO REST(JSON) 클라이언트. 주소에 서비스 키가 있으므로 주소, 응답 본문, 원인 예외를 밖으로 내보내지 않는다. */
public class HttpTransportApiClient implements TransportApiClient {
    static final int PAGE_SIZE = 500;
    private static final int NODE_PAGE_SIZE = 5000;
    private static final String NO_DATA = "03";
    private static final String QUOTA = "22";
    private static final String RATE_LIMITED = "23";
    private static final Set<String> AUTH_CODES = Set.of("20", "21", "30", "31", "32", "33");
    private static final Pattern XML_CODE =
            Pattern.compile("<(?:returnReasonCode|resultCode)>\\s*(\\d+)\\s*</");
    private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyyMMddHHmm");

    private final HttpClient httpClient;
    private final TransportProperties properties;
    private final ObjectMapper objectMapper;

    public HttpTransportApiClient(HttpClient httpClient, TransportProperties properties, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public Page<Node> busTerminals(TransportMode mode, int page) {
        String operation = switch (mode) {
            case EXPRESS_BUS -> "ExpBusInfo/GetExpBusTrminlList";
            case INTERCITY_BUS -> "SuburbsBusInfo/GetSuberbsBusTrminlList";
            case TRAIN, FLIGHT -> throw new IllegalArgumentException(mode + " has no bus terminals");
        };
        return page(operation, Map.of(), page, NODE_PAGE_SIZE,
                item -> node(text(item, "terminalId"), text(item, "terminalNm"), text(item, "cityName")));
    }

    @Override
    public List<City> trainCities() {
        return page("TrainInfo/GetCtyCodeList", Map.of(), 1, PAGE_SIZE, item -> {
            String code = text(item, "citycode");
            return code == null ? null : new City(code, text(item, "cityname"));
        }).items();
    }

    @Override
    public Page<Node> trainStations(City city, int page) {
        return page("TrainInfo/GetCtyAcctoTrainSttnList", Map.of("cityCode", city.code()), page, PAGE_SIZE,
                item -> node(text(item, "nodeid"), text(item, "nodename"), city.name()));
    }

    @Override
    public Page<TransportTrip> trips(
            TransportMode mode, String originExternalId, String destinationExternalId, LocalDate date, int page) {
        boolean train = mode == TransportMode.TRAIN;
        String operation = switch (mode) {
            case EXPRESS_BUS -> "ExpBusInfo/GetStrtpntAlocFndExpbusInfo";
            case INTERCITY_BUS -> "SuburbsBusInfo/GetStrtpntAlocFndSuberbsBusInfo";
            case TRAIN -> "TrainInfo/GetStrtpntAlocFndTrainInfo";
            case FLIGHT -> throw new IllegalArgumentException("Flight fares are not looked up.");
        };
        Map<String, String> params = new LinkedHashMap<>();
        params.put(train ? "depPlaceId" : "depTerminalId", originExternalId);
        params.put(train ? "arrPlaceId" : "arrTerminalId", destinationExternalId);
        params.put("depPlandTime", DATE.format(date));
        return page(operation, params, page, PAGE_SIZE, item -> {
            LocalDateTime departAt = time(text(item, train ? "depplandtime" : "depPlandTime"));
            if (departAt == null || !departAt.toLocalDate().equals(date)) {
                return null;
            }
            String grade = text(item, train ? "traingradename" : "gradeNm");
            return new TransportTrip(grade == null ? "등급 정보 없음" : grade,
                    fare(text(item, train ? "adultcharge" : "charge")),
                    departAt,
                    time(text(item, train ? "arrplandtime" : "arrPlandTime")));
        });
    }

    /** 변환 결과가 null인 항목은 뺀다. */
    private <T> Page<T> page(
            String operation, Map<String, String> params, int pageNo, int size, Function<JsonNode, T> mapper) {
        Map<String, String> query = new LinkedHashMap<>(params);
        query.put("numOfRows", Integer.toString(size));
        query.put("pageNo", Integer.toString(pageNo));
        JsonNode body = call(operation, query);
        JsonNode item = body.path("items").path("item");
        List<JsonNode> raw = new ArrayList<>();
        if (item.isArray()) {
            item.forEach(raw::add);
        } else if (item.isObject()) {
            raw.add(item);
        }
        Long total = number(text(body, "totalCount"));
        if (raw.isEmpty() && (total == null || total > 0)) {
            // 총 건수가 0일 때만 결과가 없는 것이다. 본문이 빠진 응답을 "편 없음"으로 저장하지 않는다
            throw new TransportApiException(Kind.TEMPORARY, "MISSING_ITEMS");
        }
        boolean last = raw.isEmpty() || (total == null ? raw.size() < size : (long) pageNo * size >= total);
        return new Page<>(raw.stream().map(mapper).filter(Objects::nonNull).toList(), last);
    }

    private JsonNode call(String operation, Map<String, String> params) {
        if (!properties.hasServiceKey()) {
            throw new TransportApiException(Kind.AUTH, "NO_SERVICE_KEY");
        }
        HttpResponse<String> response = send(request(operation, params));
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body().strip();
        if (body.startsWith("<")) {
            // 게이트웨이 오류는 JSON을 요청해도 XML로 온다. HTTP 상태보다 자세한 코드가 들어 있다
            Matcher matcher = XML_CODE.matcher(body);
            throw matcher.find() ? classify(twoDigits(matcher.group(1))) : classifyStatus(status);
        }
        if (status != 200) {
            throw classifyStatus(status);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body).path("response");
        } catch (JacksonException exception) {
            throw new TransportApiException(Kind.TEMPORARY, "INVALID_JSON");
        }
        String code = text(root.path("header"), "resultCode");
        if (code == null) {
            throw new TransportApiException(Kind.TEMPORARY, "MISSING_RESULT_CODE");
        }
        code = twoDigits(code);
        if (NO_DATA.equals(code)) {
            return objectMapper.createObjectNode().put("totalCount", 0);
        }
        if (!"00".equals(code)) {
            throw classify(code);
        }
        return root.path("body");
    }

    /** 응답 본문까지 callTimeout 안에 받는다. HttpRequest.timeout은 헤더가 올 때까지만 잰다. */
    private HttpResponse<String> send(HttpRequest request) {
        CompletableFuture<HttpResponse<String>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return future.get(properties.callTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new TransportApiException(Kind.TEMPORARY, "TIMEOUT");
        } catch (ExecutionException exception) {
            throw new TransportApiException(
                    Kind.TEMPORARY, "IO_" + exception.getCause().getClass().getSimpleName());
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new TransportApiException(Kind.TEMPORARY, "INTERRUPTED");
        }
    }

    private HttpRequest request(String operation, Map<String, String> params) {
        String key = properties.serviceKey().strip();
        // 포털의 "Encoding" 키(이미 %인코딩됨)는 그대로, "Decoding" 키는 인코딩해서 보낸다
        StringBuilder url = new StringBuilder(properties.baseUrl()).append('/').append(operation)
                .append("?serviceKey=").append(key.contains("%") ? key : encode(key)).append("&_type=json");
        params.forEach((name, value) -> url.append('&').append(name).append('=').append(encode(value)));
        try {
            return HttpRequest.newBuilder(URI.create(url.toString())).header("Accept", "application/json").GET().build();
        } catch (IllegalArgumentException exception) {
            // 이 예외의 메시지에는 키가 든 주소가 들어 있다
            throw new TransportApiException(Kind.AUTH, "MALFORMED_REQUEST");
        }
    }

    private static TransportApiException classify(String code) {
        if (RATE_LIMITED.equals(code)) {
            return new TransportApiException(Kind.RATE_LIMITED, code);
        }
        if (QUOTA.equals(code)) {
            return new TransportApiException(Kind.QUOTA, code);
        }
        return new TransportApiException(AUTH_CODES.contains(code) ? Kind.AUTH : Kind.TEMPORARY, code);
    }

    private static TransportApiException classifyStatus(int status) {
        Kind kind = switch (status) {
            case 429 -> Kind.RATE_LIMITED;
            case 401, 403 -> Kind.AUTH;
            default -> Kind.TEMPORARY;
        };
        return new TransportApiException(kind, "HTTP_" + status);
    }

    private static Node node(String externalId, String name, String cityName) {
        return externalId == null || name == null ? null : new Node(externalId, name, cityName);
    }

    private static String twoDigits(String code) {
        return code.length() >= 2 ? code.substring(code.length() - 2) : "0" + code;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isContainer()) {
            throw new TransportApiException(Kind.TEMPORARY, "UNEXPECTED_FIELD");
        }
        String text = value.asString().strip();
        return text.isEmpty() ? null : text;
    }

    private static Long number(String text) {
        try {
            return text == null ? null : Long.valueOf(text.replace(",", ""));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** 빈 값과 0은 운임을 모르는 것으로 본다. */
    private static Long fare(String text) {
        Long amount = number(text);
        return amount == null || amount <= 0 ? null : amount;
    }

    /** `202612230045`(버스)와 `20261223051300`(기차)을 분까지 읽는다. */
    private static LocalDateTime time(String text) {
        if (text == null || text.length() < 12) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.substring(0, 12), MINUTE);
        } catch (DateTimeException exception) {
            return null;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
