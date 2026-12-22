package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.ssafy.planner.service.FeeText.Fee;
import com.ssafy.planner.service.FeeText.State;
import com.ssafy.planner.service.FeeText.Suggestion;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 요금 글에서 금액 읽기(결정 D46). 앞의 형식은 2026-12-22에 받은 공연 100건에서 가져왔다. */
class FeeTextTest {
    /** 정렬 금액 | 자동으로 채울 금액(여러 가지면 -) | 글 */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\0', textBlock = """
            10000 | 10000 | 전석 10,000원
            20000 | 20000 | 전석 2만원 (초중고대 50%)
            20000 | 20000 | 일반석 20,000원 (학생 50% 할인)
            50000 | 50000 | 일반석 5만원
            45000 | 45000 | 정가 45,000원
            60000 | 60000 | 정가 60,000원 / 얼리버드할인 15,000원
            66000 | 66000 | 오단석 66,000원
            30000 | -     | R석 8만원, S석 6만원, A석 3만원
            55000 | -     | VIP석 88,000원 / R석 77,000원 / S석 66,000원 / A석 55,000원
            50000 | -     | 1층석 70,000원, 2층석 50,000원
            10000 | -     | R석 77,000원, S석 55,000원, 만원의 행복석  10,000원
            17000 | -     | 평일 17,000원 (학생 평일 16,000원) / 토요일 13시, 17시, 19시 22,000원 / 일요일 13시 19,000원
            5000  | 5000  | 성인 5,000원 / 어린이 2,000원
            3000  | 3000  | 성인 3,000원, 경로 무료
            15000 | 15000 | 1만 5천원
            12000 | -     | 사전예매 12,000원 현장 15,000원
            """)
    void readsTheLowestRegularAdultAmount(long sortAmount, String suggested, String text) {
        Fee fee = FeeText.read(text);

        assertEquals(State.PAID, fee.state());
        assertEquals(sortAmount, fee.sortAmount());
        assertEquals(suggested.equals("-") ? null : Long.valueOf(suggested), fee.suggestedAmount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"무료", "전석무료", "0원"})
    void readsFree(String text) {
        Fee fee = FeeText.read(text);

        assertEquals(State.FREE, fee.state());
        assertEquals(0, fee.sortAmount());
        assertEquals(0, fee.suggestedAmount());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", " ", "홈페이지 참조", "일반석 35,000", "연간회원권 1,000,000원",
            "10주년 뽈뽀(문어) SET 135,000원, 10주년 스테이크 SET 99,000원",
            "어린이 2,000원", "만 7세 이상 20,000원", "2인 40,000원", "3~5만원",
            "전석 무료(주차 유료)", "어린이 무료", "무료 또는 유료", "R석 30,000원, S석 20,000",
            "전석 99999999999999999999원"
    })
    void neverGuesses(String text) {
        Fee fee = FeeText.read(text);

        assertEquals(State.UNKNOWN, fee.state());
        assertNull(fee.sortAmount());
        assertNull(fee.suggestedAmount());
    }

    @Test
    void keepsEveryReadableAmountAsAChoiceWithItsLabel() {
        assertEquals(List.of(new Suggestion("성인", 5000), new Suggestion("어린이", 2000)),
                FeeText.read("성인 5,000원 / 어린이 2,000원").suggestions());
        assertEquals(List.of(new Suggestion("어린이", 2000)), FeeText.read("어린이 2,000원").suggestions());
        String many = String.join(", ", IntStream.rangeClosed(1, 15).mapToObj(i -> i + "층석 " + i + "만원").toList());
        assertEquals(10, FeeText.read(many).suggestions().size());
        assertEquals(10_000, FeeText.read(many).sortAmount());
    }

    @Test
    void appliesAHeadingToTheAmountsBelowIt() {
        Fee fee = FeeText.read("[정가]\nR석 50,000원, S석 40,000원\n[얼리버드]\nR석 25,000원, S석 20,000원");

        assertEquals(40_000, fee.sortAmount());
        assertNull(fee.suggestedAmount());
    }
}
