package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.ssafy.planner.external.TourApiClient.TourApiFee;
import com.ssafy.planner.service.FeeText.State;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 글은 2026-12-22에 받은 실제 TourAPI 응답에서 골랐다. */
class AttractionFeeTextTest {
    @Test
    void readsRealTexts() {
        expect("무료", State.FREE, 0L, 0L);
        expect("무료※ 체험 비는 별도이므로 홈페이지 참조", State.FREE, 0L, 0L);
        expect("3,000원※ 무료 : 매월 마지막 수요일(문화가 있는 날) / 만 24세 이하 / 만 65세 이상 / 국가유공자", State.PAID, 3_000L, 3_000L);
        expect("- 일반 10,000원- 유아 7,000원- 가족탕 일반 40,000원- 스크린골프 1일 12,000원※ 자세한 사항은 전화문의 요망",
                State.PAID, 10_000L, 10_000L);
        expect("- 풀코스 80,000원- 10㎞ 60,000원", State.PAID, 60_000L, null);
        expect("- 온라인 예매 8,000원- 현장 구매 10,000원※ 무료- 초등학생 이하", State.PAID, 8_000L, null);
        expect("- 사전예매가 7,000원- 현장구매가 10,000원", State.PAID, 7_000L, null);
        expect("공연 및 시설 별로 상이함", State.UNKNOWN, null, null);
        expect("무료(일부 프로그램 유료)", State.UNKNOWN, null, null);
    }

    @Test
    void restoresLostLineBreaksAndRemovesHtml() {
        assertEquals("- 온라인 예매 8,000원\n- 현장 구매 10,000원\n※ 무료\n- 초등학생 이하",
                text("- 온라인 예매 8,000원- 현장 구매 10,000원※ 무료- 초등학생 이하"));
        assertEquals("어른 3,000원\n어린이 1,000원", text("<b>어른</b> 3,000원<br>어린이 1,000원<script>x()</script>"));
        assertEquals("1,000원 - 3,000원", text("1,000원 - 3,000원"));
        assertNull(text("<p> </p>"));
        assertNull(AttractionFeeText.toText(List.of()));
    }

    @Test
    void namesSectionsAndNeverPicksOneOfDifferentAmounts() {
        assertEquals("[시설이용료] 무료", AttractionFeeText.toText(List.of(new TourApiFee("시설이용료", "무료"))));
        assertEquals("무료", AttractionFeeText.toText(List.of(new TourApiFee("입장료", "무료"))));

        String same = AttractionFeeText.toText(List.of(
                new TourApiFee("입장료", "무료"), new TourApiFee("관람료", "무료")));
        assertEquals("[입장료] 무료\n[관람료] 무료", same);
        assertEquals(State.FREE, AttractionFeeText.read(same).state());

        FeeText.Fee different = AttractionFeeText.read(AttractionFeeText.toText(List.of(
                new TourApiFee("입장료", "어른 3,000원"), new TourApiFee("시설이용료", "어른 5,000원"))));
        assertEquals(State.UNKNOWN, different.state());
        assertNull(different.sortAmount());
        assertNull(different.suggestedAmount());
        assertEquals(List.of(3_000L, 5_000L), different.suggestions().stream().map(FeeText.Suggestion::amount).toList());
        assertEquals(State.UNKNOWN, AttractionFeeText.read(null).state());
    }

    private static String text(String raw) {
        return AttractionFeeText.toText(List.of(new TourApiFee(null, raw)));
    }

    private static void expect(String raw, State state, Long sortAmount, Long suggestedAmount) {
        FeeText.Fee fee = AttractionFeeText.read(text(raw));
        assertEquals(state, fee.state(), raw);
        assertEquals(sortAmount, fee.sortAmount(), raw);
        assertEquals(suggestedAmount, fee.suggestedAmount(), raw);
    }
}
