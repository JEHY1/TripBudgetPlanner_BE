package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.ssafy.planner.repository.TripSharingRepository.Profile;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TripPeopleTest {
    @Test
    void defaultMaskWhenNicknameAndMaskDoNotBothCollide() {
        assertEquals(Map.of(1L, "mi***", 2L, "mi***", 3L, "j***"), TripPeople.disambiguate(Map.of(
                1L, new Profile("민호", "minho01"),
                2L, new Profile("지수", "minho02"),
                3L, new Profile("민호", "jx"))));
    }

    @Test
    void showsMoreUntilSameNicknamesAreTellable() {
        assertEquals(Map.of(1L, "minho01***", 2L, "minho02***", 3L, "m***"), TripPeople.disambiguate(Map.of(
                1L, new Profile("민호", "minho01"),
                2L, new Profile("민호", "minho02"),
                3L, new Profile("민호", "mo"))));
    }

    @Test
    void shorterIdThatIsAPrefixStaysWhole() {
        assertEquals(Map.of(1L, "abc***", 2L, "abcd***"), TripPeople.disambiguate(Map.of(
                1L, new Profile("같음", "abc"),
                2L, new Profile("같음", "abcd"))));
    }

    @Test
    void countsCodePoints() {
        assertEquals(Map.of(1L, "😀a***", 2L, "😀b***"), TripPeople.disambiguate(Map.of(
                1L, new Profile("n", "😀a1"),
                2L, new Profile("n", "😀b1"))));
    }
}
