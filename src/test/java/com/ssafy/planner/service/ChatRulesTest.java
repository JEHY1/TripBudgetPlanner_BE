package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.model.RegionRecord;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 챗봇의 순수 규칙: 지역 이름, 예보 격자와 발표 시각, 일반 텍스트, 도움말. */
class ChatRulesTest {
    private static final List<RegionRecord> REGIONS = List.of(
            new RegionRecord(1, "1", "서울특별시", null),
            new RegionRecord(32, "32", "강원특별자치도", null),
            new RegionRecord(38, "38", "전남광주통합특별시", null),
            new RegionRecord(39, "39", "제주특별자치도", null));

    @Test
    void resolvesRegionNames() {
        for (String name : List.of("제주", "제주도", "제주특별자치도")) {
            assertEquals("39", ChatRegions.resolve(name, REGIONS).region().code(), name);
        }
        assertEquals("38", ChatRegions.resolve("광주", REGIONS).region().code());
        assertEquals("38", ChatRegions.resolve("전남광주통합특별시", REGIONS).region().code());
        ChatRegions.Area gangneung = ChatRegions.resolve("강원 강릉시", REGIONS);
        assertEquals("32", gangneung.region().code());
        assertEquals("강릉시", gangneung.district());
        assertNull(ChatRegions.resolve("서울숲", REGIONS).region(), "지명은 시도로 보지 않는다");
        assertEquals("강릉", ChatRegions.resolve("강릉", REGIONS).district());
        assertNull(ChatRegions.resolve(" ", REGIONS).district());
    }

    @Test
    void everyRegionHasForecastCities() {
        for (String code : List.of("1", "2", "3", "4", "6", "7", "8", "31", "32", "33", "34", "35", "36", "37", "38", "39")) {
            assertFalse(ChatRegions.cities(code).isEmpty(), code);
        }
        assertEquals("강릉", ChatRegions.nearestCity("32", null, null, "강원특별자치도 속초시 1").orElseThrow().name());
        assertEquals("춘천", ChatRegions.nearestCity("32", 37.4, 128.6, "강원특별자치도 정선군 1").orElseThrow().name());
        assertEquals("여수", ChatRegions.nearestCity("38", 34.9, 127.5, null).orElseThrow().name());
    }

    /** 격자 값은 기상청 활용가이드의 예시(서울 60,127)와 널리 쓰이는 시도 격자다. */
    @Test
    void convertsCoordinatesToForecastGrid() {
        assertArrayEquals(new int[] {60, 127}, ChatWeatherService.grid(37.5665, 126.9780));
        assertArrayEquals(new int[] {98, 76}, ChatWeatherService.grid(35.1796, 129.0756));
    }

    @Test
    void picksTheLatestPublishedForecast() {
        assertEquals(at(21, 2), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 5, 10)));
        assertEquals(at(21, 5), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 5, 15)));
        assertEquals(at(20, 23), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 1, 0)));
        assertEquals(at(20, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 6, 10)));
        assertEquals(at(21, 6), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 18, 0)));
        assertEquals(at(21, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 18, 30)));
    }

    /** 자정 직후에는 날짜가 바뀌어도 전날 발표가 최신이다. */
    @Test
    void picksYesterdaysForecastJustAfterMidnight() {
        assertEquals(at(20, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 0, 10)));
        assertEquals(at(20, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 0, 29)));
        assertEquals(at(20, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 6, 29)));
        assertEquals(at(21, 6), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 6, 40)));
        assertEquals(at(21, 18), ChatWeatherService.midIssue(LocalDateTime.of(2026, 12, 21, 23, 50)));
        assertEquals(LocalDateTime.of(2026, 12, 31, 18, 0), ChatWeatherService.midIssue(LocalDateTime.of(2027, 1, 1, 0, 10)));
        assertEquals(at(20, 23), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 0, 10)));
        assertEquals(at(20, 23), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 0, 20)));
        assertEquals(at(21, 23), ChatWeatherService.shortIssue(LocalDateTime.of(2026, 12, 21, 23, 50)));
        assertEquals(LocalDateTime.of(2026, 12, 31, 23, 0), ChatWeatherService.shortIssue(LocalDateTime.of(2027, 1, 1, 0, 10)));
    }

    private static LocalDateTime at(int day, int hour) {
        return LocalDateTime.of(2026, 12, day, hour, 0);
    }

    @Test
    void answersArePlainText() {
        assertEquals("제목\n굵게 와 링크", ChatText.answer("## 제목\n**굵게** 와 [링크](http://a.b/c)", 100));
        assertEquals("보세요 에서", ChatText.answer("보세요 https://example.com/a?b=c에서", 100));
        assertEquals("<b>는 글자 그대로", ChatText.answer("<b>는 글자 그대로", 100));
        assertEquals("가나…", ChatText.truncate("가나다라", 3));
        assertEquals("가…", ChatText.truncate("가😀다라", 3), "이모지를 반으로 자르지 않는다");
    }

    @Test
    void helpTopicsHaveContent() {
        ChatHelp help = new ChatHelp();
        assertEquals(List.of("여행 만들기와 수정", "장소 찾기와 담기", "예산 관리", "소비 기록", "영수증으로 기록",
                "리포트와 결산", "알림", "내 계정", "여행 도우미"), help.topics());
        assertTrue(help.topics().stream().noneMatch(topic -> help.find(topic).isBlank()));
        assertNull(help.find("항공권 예약"));
    }
}
