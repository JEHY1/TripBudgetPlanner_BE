package com.ssafy.planner.service;

import com.ssafy.planner.external.TourApiClient.TourApiFee;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** TourAPI의 입장료 안내를 저장할 글로 바꾸고 금액을 읽는다(결정 D47). 금액 규칙은 {@link FeeText}와 같다. */
final class AttractionFeeText {
    private static final int MAX_LENGTH = 5000;
    /** 원본에서 줄바꿈이 사라져 "8,000원- 현장 구매 10,000원※ 무료"처럼 붙어 온다. */
    private static final Pattern LOST_LINE_BREAK = Pattern.compile("(?<=[^\\s])\\s*(?=※)|(?<=[^\\s\\-])(?=- )");
    private static final Pattern SECTION = Pattern.compile("(?m)^\\[(?:입장료|관람료|시설이용료)] ");

    private AttractionFeeText() {
    }

    /** 저장할 글. 안내가 없으면 null. 항목이 여럿이거나 입장료가 아닌 이용료면 항목 이름을 앞에 붙인다. */
    static String toText(List<TourApiFee> fees) {
        List<String> parts = new ArrayList<>();
        for (TourApiFee fee : fees) {
            String text = ExternalText.plain(fee.text(), MAX_LENGTH);
            if (text != null) {
                text = LOST_LINE_BREAK.matcher(text).replaceAll("\n");
                boolean named = fee.name() != null && (fees.size() > 1 || fee.name().equals("시설이용료"));
                parts.add(named ? "[" + fee.name() + "] " + text : text);
            }
        }
        return parts.isEmpty() ? null : AttractionSyncService.truncate(String.join("\n", parts), MAX_LENGTH);
    }

    /** 항목끼리 금액이 다르면 무엇을 내야 하는지 알 수 없으므로 금액을 정하지 않고 후보만 준다. */
    static FeeText.Fee read(String text) {
        if (text == null) {
            return FeeText.read(null);
        }
        List<FeeText.Fee> fees = SECTION.splitAsStream(text).filter(part -> !part.isBlank())
                .map(FeeText::read).toList();
        if (fees.size() < 2) {
            return fees.isEmpty() ? FeeText.read(null) : fees.get(0);
        }
        List<FeeText.Suggestion> suggestions = new ArrayList<>(new LinkedHashSet<>(
                fees.stream().flatMap(fee -> fee.suggestions().stream()).toList()));
        FeeText.Fee first = fees.get(0);
        boolean same = fees.stream().allMatch(fee -> fee.state() == first.state()
                && Objects.equals(fee.sortAmount(), first.sortAmount())
                && Objects.equals(fee.suggestedAmount(), first.suggestedAmount()));
        return same ? new FeeText.Fee(first.state(), first.sortAmount(), suggestions, first.suggestedAmount())
                : new FeeText.Fee(FeeText.State.UNKNOWN, null, suggestions, null);
    }
}
