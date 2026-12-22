package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiClient.SyncPageQuery;
import com.ssafy.planner.external.TourApiClient.TourApiFee;
import com.ssafy.planner.external.TourApiClient.TourApiItem;
import com.ssafy.planner.external.TourApiClient.TourApiPage;
import com.ssafy.planner.external.TourApiMockServer.Response;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class HttpTourApiClientTest {
    private static final String KEY = "test-service-key/with+chars==";

    private TourApiMockServer server;
    private TourApiProperties properties;
    private HttpTourApiClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new TourApiMockServer();
        properties = new TourApiProperties();
        properties.setBaseUrl(server.baseUrl());
        properties.setServiceKey(KEY);
        properties.setReadTimeout(Duration.ofSeconds(5));
        client = new HttpTourApiClient(HttpClient.newHttpClient(), properties, JsonMapper.builder().build());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /** 한 칸이 배열이나 객체여도 목록 전체를 버리지 않고 그 칸만 빈 값으로 본다. */
    @ParameterizedTest
    @CsvSource(value = {"['a'] | ", "[] | ", "{'a': 1} | ", "null | ", "12.5 | 12.5", "\"글\" | 글"}, delimiter = '|')
    void unreadableFieldInAListIsEmpty(String json, String expected) {
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 2, "["
                + TourApiMockServer.item("1", "덕수궁", "11", "1").replace("\"126.97\"", json.replace('\'', '"')) + ","
                + TourApiMockServer.item("2", "경복궁", "11", "1") + "]")));

        List<TourApiItem> items = client.fetchSyncPage(new SyncPageQuery("12", null, "1", "C", 1, 10)).items();

        assertEquals(List.of("덕수궁", "경복궁"), items.stream().map(TourApiItem::title).toList());
        assertEquals(expected, items.get(0).mapX());
        assertEquals("126.97", items.get(1).mapX());
    }

    /** 소개가 없다고 저장하면 다시 받지 않으므로, 읽지 못한 소개는 실패다. */
    @ParameterizedTest
    @ValueSource(strings = {"[\"소개\"]", "[]", "{\"a\": 1}"})
    void unreadableOverviewIsAFailure(String json) {
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 1, "[{\"overview\": " + json + "}]")));
        TourApiException failure =
                assertThrows(TourApiException.class, () -> client.fetchOverview("1", Duration.ofSeconds(5)));
        assertEquals(TourApiException.Kind.NON_RETRYABLE, failure.kind());
        assertEquals("UNEXPECTED_FIELD", failure.code());
    }

    /** 건수를 모르는 쪽을 마지막 쪽으로 보면 전체 스캔이 일찍 끝나 관광지를 끌 수 있다. */
    @Test
    void unreadableTotalCountIsAFailure() {
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 7, null)
                .replace("\"totalCount\": 7", "\"totalCount\": [7]")));
        TourApiException failure = assertThrows(TourApiException.class,
                () -> client.fetchSyncPage(new SyncPageQuery("12", null, "1", "C", 1, 10)));
        assertEquals(TourApiException.Kind.RETRYABLE, failure.kind());
    }

    @Test
    void readsFeeTextFromTheFieldOfEachType() {
        Duration timeout = Duration.ofSeconds(5);
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 1, switch (
                request.operation() + request.params().get("contentTypeId")) {
            case "detailIntro214" -> "[{\"usefee\": \"무료\", \"usetimefestival\": \"다른 칸\"}]";
            case "detailIntro215" -> "[{\"usefee\": \"다른 칸\", \"usetimefestival\": \"5,000원\"}]";
            case "detailInfo212" -> """
                    [{"infoname": "화장실", "infotext": "있음"}, {"infoname": "입 장 료", "infotext": "어른 1,000원"},
                     {"infoname": "시설이용료", "infotext": ""}, {"infoname": "주차요금", "infotext": "2,000원"},
                     {"infoname": "관람료", "infotext": "무료"}]""";
            default -> null;
        })));

        assertEquals(List.of(new TourApiFee(null, "무료")), client.fetchFees("1", "14", timeout));
        assertEquals(List.of(new TourApiFee(null, "5,000원")), client.fetchFees("1", "15", timeout));
        assertEquals(List.of(new TourApiFee("입장료", "어른 1,000원"), new TourApiFee("관람료", "무료")),
                client.fetchFees("1", "12", timeout));
        assertEquals("1", server.requests().get(2).params().get("contentId"));

        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 1, "[{\"usefee\": \"\"}]")));
        assertEquals(List.of(), client.fetchFees("1", "14", timeout));
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 0, null)));
        assertEquals(List.of(), client.fetchFees("1", "12", timeout));
        assertThrows(IllegalArgumentException.class, () -> client.fetchFees("1", "28", timeout));

        // 요금이 아닌 항목이 이상한 것은 요금과 상관없다
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 2,
                "[{\"infoname\": \"주차\", \"infotext\": []}, {\"infoname\": \"입장료\", \"infotext\": \"무료\"}]")));
        assertEquals(List.of(new TourApiFee("입장료", "무료")), client.fetchFees("1", "12", timeout));
    }

    @Test
    void parsesSyncListPageAndSendsRequiredParameters() {
        server.handler(request -> Response.json(TourApiMockServer.okBody(2, 2, 3,
                "[" + TourApiMockServer.item("1001", "덕수궁", "11", "1") + ","
                        + TourApiMockServer.item("1002", "숨김 콘텐츠", "11", "0") + "]")));

        TourApiPage page = client.fetchSyncPage(new SyncPageQuery("12", "20251218", null, "C", 2, 2));

        assertEquals(3, page.totalCount());
        assertEquals(2, page.pageNo());
        assertEquals(2, page.items().size());
        TourApiItem first = page.items().get(0);
        assertEquals("1001", first.contentId());
        assertEquals("12", first.contentTypeId());
        assertEquals("덕수궁", first.title());
        assertEquals("서울특별시 중구 세종대로 99", first.addr1());
        assertEquals("(정동)", first.addr2());
        assertEquals("11", first.lDongRegnCd());
        assertEquals("1", first.showflag());
        assertTrue(first.firstImage().startsWith("http://tong.visitkorea.or.kr/"));
        assertEquals("0", page.items().get(1).showflag());

        TourApiMockServer.Request request = server.requests().get(0);
        assertEquals("areaBasedSyncList2", request.operation());
        assertEquals(KEY, request.params().get("serviceKey"));
        assertEquals("ETC", request.params().get("MobileOS"));
        assertEquals("TripBudgetPlanner", request.params().get("MobileApp"));
        assertEquals("json", request.params().get("_type"));
        assertEquals("12", request.params().get("contentTypeId"));
        assertEquals("20251218", request.params().get("modifiedtime"));
        assertEquals("2", request.params().get("pageNo"));
        assertEquals("2", request.params().get("numOfRows"));
        assertEquals("C", request.params().get("arrange"));
        assertFalse(request.params().containsKey("showflag"));
    }

    @Test
    void acceptsSingleObjectItemAndEmptyItems() {
        server.handler(request -> "1".equals(request.params().get("pageNo"))
                ? Response.json(TourApiMockServer.okBody(1, 10, 1, TourApiMockServer.item("2001", "단건", "50", "1")))
                : Response.json(TourApiMockServer.okBody(2, 10, 1, null)));

        TourApiPage single = client.fetchSyncPage(new SyncPageQuery("12", null, "1", "A", 1, 10));
        TourApiPage empty = client.fetchSyncPage(new SyncPageQuery("12", null, "1", "A", 2, 10));

        assertEquals(List.of("2001"), single.items().stream().map(TourApiItem::contentId).toList());
        assertTrue(empty.items().isEmpty());
        assertEquals("1", server.requests().get(0).params().get("showflag"));
    }

    @Test
    void noDataResultCodeIsAnEmptyPage() {
        server.handler(request -> Response.json(
                "{\"response\": {\"header\": {\"resultCode\": \"0003\", \"resultMsg\": \"NODATA_ERROR\"}}}"));

        assertTrue(client.fetchSyncPage(new SyncPageQuery("12", null, "1", "A", 1, 10)).items().isEmpty());
    }

    @Test
    void parsesSidoRegions() {
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 100, 2,
                "[{\"rnum\": 1, \"code\": \"11\", \"name\": \"서울특별시\"}, {\"rnum\": 2, \"code\": \"26\", \"name\": \"부산광역시\"}]")));

        List<TourApiClient.TourApiRegion> regions = client.fetchSidoRegions();

        assertEquals(List.of(new TourApiClient.TourApiRegion("11", "서울특별시"),
                new TourApiClient.TourApiRegion("26", "부산광역시")), regions);
        assertEquals("ldongCode2", server.requests().get(0).operation());
        assertEquals("N", server.requests().get(0).params().get("lDongListYn"));
        assertNull(server.requests().get(0).params().get("lDongRegnCd"));
    }

    @Test
    void classifiesErrorsWithoutLeakingTheKey() {
        SyncPageQuery query = new SyncPageQuery("12", null, "1", "A", 1, 10);

        server.handler(request -> new Response(200, TourApiMockServer.gatewayError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR")));
        TourApiException quota = assertThrows(TourApiException.class, () -> client.fetchSyncPage(query));
        assertEquals(TourApiException.Kind.ABORT_RUN, quota.kind());
        assertEquals("22", quota.code());

        server.handler(request -> new Response(200, TourApiMockServer.gatewayError("30", "SERVICE_KEY_IS_NOT_REGISTERED_ERROR")));
        assertEquals(TourApiException.Kind.ABORT_RUN,
                assertThrows(TourApiException.class, () -> client.fetchSyncPage(query)).kind());

        server.handler(request -> new Response(503, "unavailable"));
        TourApiException unavailable = assertThrows(TourApiException.class, () -> client.fetchSyncPage(query));
        assertEquals(TourApiException.Kind.RETRYABLE, unavailable.kind());
        assertEquals("HTTP_503", unavailable.code());

        server.handler(request -> new Response(429, ""));
        assertEquals(TourApiException.Kind.RETRYABLE,
                assertThrows(TourApiException.class, () -> client.fetchSyncPage(query)).kind());

        server.handler(request -> Response.json(
                "{\"response\": {\"header\": {\"resultCode\": \"0010\", \"resultMsg\": \"INVALID_REQUEST_PARAMETER_ERROR\"}}}"));
        TourApiException invalid = assertThrows(TourApiException.class, () -> client.fetchSyncPage(query));
        assertEquals(TourApiException.Kind.NON_RETRYABLE, invalid.kind());
        assertFalse(invalid.getMessage().contains(KEY));

        server.handler(request -> Response.json("not json"));
        assertEquals(TourApiException.Kind.RETRYABLE,
                assertThrows(TourApiException.class, () -> client.fetchSyncPage(query)).kind());
    }

    @Test
    void connectionFailureIsRetryableAndHidesTheUrl() {
        properties.setBaseUrl("http://127.0.0.1:1/B551011/KorService2");

        TourApiException failure = assertThrows(TourApiException.class,
                () -> client.fetchSyncPage(new SyncPageQuery("12", null, "1", "A", 1, 10)));

        assertEquals(TourApiException.Kind.RETRYABLE, failure.kind());
        assertFalse(failure.getMessage().contains(KEY));
        assertFalse(failure.getMessage().contains("127.0.0.1"));
    }

    @Test
    void alreadyEncodedKeyIsSentAsIs() {
        properties.setServiceKey("abc%2Bdef%3D%3D");
        server.handler(request -> Response.json(TourApiMockServer.okBody(1, 10, 0, null)));

        client.fetchSyncPage(new SyncPageQuery("12", null, "1", "A", 1, 10));

        assertTrue(server.requests().get(0).rawQuery().startsWith("serviceKey=abc%2Bdef%3D%3D&"));
        assertEquals("abc+def==", server.requests().get(0).params().get("serviceKey"));
    }
}
