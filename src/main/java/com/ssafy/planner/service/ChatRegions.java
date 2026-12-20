package com.ssafy.planner.service;

import com.ssafy.planner.model.RegionRecord;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 사용자가 말하는 지역 이름과 우리 시도(regions.code), 기상청 예보구역을 잇는 표. */
final class ChatRegions {
    /** 중기예보 구역. land는 육상예보 구역 코드, temperature는 기온예보 지점 코드. 좌표는 단기예보 격자를 구하는 데 쓴다. */
    record City(String name, double latitude, double longitude, String land, String temperature) {
    }

    private static final Map<String, String> ALIASES = aliases();
    private static final Map<String, List<City>> CITIES = cities();
    /** 강원에서 영동 예보구역에 드는 시군. 나머지는 영서다. */
    private static final List<String> GANGWON_EAST =
            List.of("강릉", "동해시", "삼척", "속초", "양양", "고성", "태백");

    private ChatRegions() {
    }

    private static Map<String, String> aliases() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("서울", "1");
        map.put("인천", "2");
        map.put("대전", "3");
        map.put("대구", "4");
        map.put("부산", "6");
        map.put("울산", "7");
        map.put("세종", "8");
        map.put("경기", "31");
        map.put("강원", "32");
        map.put("충청북도", "33");
        map.put("충북", "33");
        map.put("충청남도", "34");
        map.put("충남", "34");
        map.put("경상북도", "35");
        map.put("경북", "35");
        map.put("경상남도", "36");
        map.put("경남", "36");
        map.put("전라북도", "37");
        map.put("전북", "37");
        map.put("전라남도", "38");
        map.put("전남", "38");
        map.put("광주", "38");
        map.put("제주", "39");
        return map;
    }

    private static Map<String, List<City>> cities() {
        Map<String, List<City>> map = new LinkedHashMap<>();
        map.put("1", List.of(new City("서울", 37.5665, 126.9780, "11B00000", "11B10101")));
        map.put("2", List.of(new City("인천", 37.4563, 126.7052, "11B00000", "11B20201")));
        map.put("31", List.of(new City("수원", 37.2636, 127.0286, "11B00000", "11B20601")));
        map.put("32", List.of(
                new City("춘천", 37.8813, 127.7298, "11D10000", "11D10301"),
                new City("강릉", 37.7519, 128.8761, "11D20000", "11D20501")));
        map.put("3", List.of(new City("대전", 36.3504, 127.3845, "11C20000", "11C20401")));
        map.put("8", List.of(new City("세종", 36.4800, 127.2890, "11C20000", "11C20404")));
        map.put("34", List.of(new City("홍성", 36.6013, 126.6608, "11C20000", "11C20104")));
        map.put("33", List.of(new City("청주", 36.6424, 127.4890, "11C10000", "11C10301")));
        map.put("38", List.of(
                new City("광주", 35.1595, 126.8526, "11F20000", "11F20501"),
                new City("목포", 34.8118, 126.3922, "11F20000", "21F20801"),
                new City("여수", 34.7604, 127.6622, "11F20000", "11F20401")));
        map.put("37", List.of(new City("전주", 35.8242, 127.1480, "11F10000", "11F10201")));
        map.put("4", List.of(new City("대구", 35.8714, 128.6014, "11H10000", "11H10701")));
        map.put("35", List.of(
                new City("안동", 36.5684, 128.7294, "11H10000", "11H10501"),
                new City("포항", 36.0190, 129.3435, "11H10000", "11H10201")));
        map.put("6", List.of(new City("부산", 35.1796, 129.0756, "11H20000", "11H20201")));
        map.put("7", List.of(new City("울산", 35.5384, 129.3114, "11H20000", "11H20101")));
        map.put("36", List.of(new City("창원", 35.2279, 128.6811, "11H20000", "11H20301")));
        map.put("39", List.of(new City("제주", 33.4996, 126.5312, "11G00000", "11G00201")));
        return map;
    }

    /** 지역 이름 해석 결과. region은 시도, district는 시도를 뺀 나머지(시군구 등)이며 둘 중 하나는 null일 수 있다. */
    record Area(RegionRecord region, String district) {
    }

    /** "강원 강릉", "강릉시", "서울특별시"처럼 들어온 이름을 시도와 나머지로 나눈다. */
    static Area resolve(String text, List<RegionRecord> regions) {
        if (text == null || text.isBlank()) {
            return new Area(null, null);
        }
        String[] parts = text.strip().split("\\s+", 2);
        Optional<RegionRecord> region = find(parts[0], regions);
        if (region.isEmpty()) {
            return new Area(null, text.strip());
        }
        return new Area(region.get(), parts.length > 1 ? parts[1] : null);
    }

    private static Optional<RegionRecord> find(String name, List<RegionRecord> regions) {
        Optional<RegionRecord> exact = regions.stream().filter(region -> region.name().equals(name)).findFirst();
        if (exact.isPresent()) {
            return exact;
        }
        return ALIASES.entrySet().stream()
                .filter(entry -> isSido(name, entry.getKey()))
                .findFirst()
                .flatMap(entry -> regions.stream().filter(region -> region.code().equals(entry.getValue())).findFirst());
    }

    /** "제주", "제주도", "제주특별자치도"는 시도, "광주시"와 "서울숲"은 시도가 아니다. */
    private static boolean isSido(String name, String alias) {
        return name.startsWith(alias)
                && name.substring(alias.length()).matches("|도|특별시|광역시|특별자치시|특별자치도|통합특별시");
    }

    static List<City> cities(String regionCode) {
        return CITIES.getOrDefault(regionCode, List.of());
    }

    /** 좌표나 주소가 있으면 가장 가까운 예보 지점, 없으면 그 시도의 대표 지점. */
    static Optional<City> nearestCity(String regionCode, Double latitude, Double longitude, String address) {
        List<City> cities = cities(regionCode);
        if ("32".equals(regionCode) && address != null) {
            boolean east = GANGWON_EAST.stream().anyMatch(address::contains);
            return Optional.of(cities.get(east ? 1 : 0));
        }
        if (latitude == null || longitude == null) {
            return cities.stream().findFirst();
        }
        return cities.stream().min(Comparator.comparingDouble(
                city -> Math.hypot(city.latitude() - latitude, (city.longitude() - longitude) * 0.8)));
    }
}
