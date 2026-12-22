package com.ssafy.planner.service;

import com.ssafy.planner.dto.PersonResponse;
import com.ssafy.planner.repository.TripSharingRepository;
import com.ssafy.planner.repository.TripSharingRepository.Profile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 여행 안에서 사람을 보여 줄 가린 아이디(결정 D48). 기본은 아이디 앞 2글자 + {@code ***}(2글자 이하면 첫 글자)다.
 * 같은 여행 사람들(만든 사람, 멤버, 지출을 기록한 사람, 영수증을 올린 사람. 나간 사람 포함) 가운데 닉네임과 가린 아이디가
 * 함께 겹치면 서로 구분될 때까지 앞 글자를 더 보여 준다. 멤버 목록, {@code owner}, {@code recordedBy},
 * {@code uploadedBy}는 모두 여기서 만든 값을 써서 같은 사람은 같은 값으로 보인다.
 */
@Component
public class TripPeople {
    private final TripSharingRepository repository;

    TripPeople(TripSharingRepository repository) {
        this.repository = repository;
    }

    /** 여행의 사람마다 가린 아이디. */
    public Map<Long, String> masks(long tripId) {
        return masks(List.of(tripId)).getOrDefault(tripId, Map.of());
    }

    /** 여행 ID마다, 사람마다 가린 아이디. */
    public Map<Long, Map<Long, String>> masks(Collection<Long> tripIds) {
        Map<Long, Map<Long, String>> result = new HashMap<>();
        repository.people(tripIds).forEach((tripId, people) -> result.put(tripId, disambiguate(people)));
        return result;
    }

    /** 닉네임과 가린 아이디가 함께 같은 사람들이 없어질 때까지 겹치는 사람의 보여 줄 글자를 하나씩 늘린다. */
    static Map<Long, String> disambiguate(Map<Long, Profile> people) {
        Map<Long, Integer> shown = new HashMap<>();
        people.forEach((id, profile) -> shown.put(id, base(profile.loginId())));
        boolean changed = true;
        while (changed) {
            changed = false;
            Map<String, List<Long>> groups = new LinkedHashMap<>();
            people.forEach((id, profile) -> groups
                    .computeIfAbsent(profile.nickname() + "\u0000" + render(profile.loginId(), shown.get(id)),
                            key -> new ArrayList<>())
                    .add(id));
            for (List<Long> group : groups.values()) {
                if (group.size() < 2) {
                    continue;
                }
                for (long id : group) {
                    String loginId = people.get(id).loginId();
                    int length = loginId.codePointCount(0, loginId.length());
                    if (shown.get(id) < length) {
                        shown.put(id, shown.get(id) + 1);
                        changed = true;
                    }
                }
            }
        }
        Map<Long, String> masks = new HashMap<>();
        people.forEach((id, profile) -> masks.put(id, render(profile.loginId(), shown.get(id))));
        return masks;
    }

    private static int base(String loginId) {
        return loginId.codePointCount(0, loginId.length()) <= 2 ? 1 : 2;
    }

    private static String render(String loginId, int shown) {
        return loginId.substring(0, loginId.offsetByCodePoints(0, shown)) + "***";
    }

    /** 가린 아이디 표에 없으면(같은 여행 사람이 아니면) 기본 규칙으로 가린다. */
    public static String maskOf(Map<Long, String> masks, long userId, String loginId) {
        String mask = masks.get(userId);
        return mask != null ? mask : PersonResponse.mask(loginId);
    }
}
