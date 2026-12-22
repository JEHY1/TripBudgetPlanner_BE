package com.ssafy.planner.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 글로 적힌 요금에서 금액을 읽는다(결정 D46). 확실하지 않으면 {@link State#UNKNOWN}이고 금액을 짐작하지 않는다.
 *
 * <p>정렬 금액은 할인 대상이 아닌 어른이 낼 수 있는 가장 적은 금액이다. 할인, 회원권, 세트, 여러 명 요금과 어린이,
 * 학생처럼 대상이 정해진 요금은 뺀다. "원"이 없는 숫자는 금액으로 보지 않는다.
 */
final class FeeText {
    enum State { FREE, PAID, UNKNOWN }

    record Suggestion(String label, long amount) {
    }

    record Fee(State state, Long sortAmount, List<Suggestion> suggestions, Long suggestedAmount) {
    }

    private static final int MAX_SUGGESTIONS = 10;
    private static final int MAX_LABEL_LENGTH = 40;
    /** 이보다 큰 금액은 요금이 아니거나 잘못 적은 것으로 본다. */
    private static final long MAX_AMOUNT = 10_000_000;
    private static final Fee UNREADABLE = new Fee(State.UNKNOWN, null, List.of(), null);

    private static final String DIGITS = "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)";
    private static final Pattern AMOUNT = Pattern.compile(
            "(?<![0-9.,])(?:(?<man>" + DIGITS + "(?:\\.[0-9]+)?)\\s*만\\s*)?(?:(?<chun>[0-9]+)\\s*천|(?<won>" + DIGITS
                    + "))?\\s*원");
    /** "3~5만원"처럼 앞 숫자의 단위를 알 수 없는 범위. */
    private static final Pattern BARE_RANGE_START = Pattern.compile("[0-9]\\s*[~∼〜\\-–]\\s*$");
    /** "일반석 35,000"처럼 단위 없이 적힌 금액. 이것이 있으면 나머지만으로 가장 적은 금액을 말할 수 없다. */
    private static final Pattern BARE_AMOUNT =
            Pattern.compile("(?<![0-9,])[0-9]{1,3}(?:,[0-9]{3})+(?![0-9,])\\s*(?=$|[,/)\\]\\n;|])");
    private static final Pattern HEADER = Pattern.compile("[\\[【〈(]([^\\[\\]【】〈〉()]{1,40})[\\]】〉)]\\s*$");
    private static final Pattern SEPARATOR = Pattern.compile("[/()\\[\\]\\n;|]");
    private static final Pattern SUFFIX_END = Pattern.compile("[/,()\\[\\]\\n;|]");

    private static final Pattern NOT_REGULAR = Pattern.compile(
            "(?i)할인|얼리\\s*버드|조기\\s*예매|(?<!비)회원|멤버|연간|시즌\\s*권|정기권|패스|이용권|세트|\\bset\\b|패키지|단체|커플|가족"
                    + "|재관람|쿠폰|적립|예약금|보증금|수수료|추가|이벤트|특가|문화누리|(?<![0-9])(?:[2-9]|[1-9][0-9])\\s*인"
                    + "|[0-9]\\s*%");
    private static final Pattern LIMITED_PERSON = Pattern.compile(
            "어린이|유아|아동|소아|초등|중등|고등|초중고|중고생|청소년|학생|청년|경로|노인|시니어|장애|유공자|군인|수험생|예술인|임산부|[0-9]+\\s*세");
    private static final Pattern ADULT = Pattern.compile("성인|어른|대인|전석|일반(?!석)");
    private static final Pattern FREE = Pattern.compile("무료|(?<![0-9,.])0\\s*원");
    private static final Pattern NOT_ALL_FREE =
            Pattern.compile("유료|주차|셔틀|음료|이하|이상|미만|또는|제외|아님|아닙|않|[0-9]\\s*%");

    private FeeText() {
    }

    static Fee read(String text) {
        if (text == null || text.isBlank()) {
            return UNREADABLE;
        }
        boolean uncertain = BARE_AMOUNT.matcher(text).find();
        List<Suggestion> all = new ArrayList<>();
        List<Suggestion> regular = new ArrayList<>();
        List<Suggestion> adult = new ArrayList<>();
        String header = "";
        int previousEnd = 0;
        Matcher matcher = AMOUNT.matcher(text);
        while (matcher.find()) {
            if (matcher.group("man") == null && matcher.group("chun") == null && matcher.group("won") == null) {
                continue;
            }
            Long amount = amount(matcher);
            String before = text.substring(previousEnd, matcher.start());
            if (amount == null || BARE_RANGE_START.matcher(before).find()) {
                uncertain = true;
                previousEnd = matcher.end();
                continue;
            }
            header = header(before, header);
            String label = label(before);
            // 바로 뒤에 붙은 "할인"까지 본다. 괄호 안은 덧붙인 설명이라 이 금액의 조건으로 보지 않는다
            String context = label + " " + after(text, matcher.end());
            previousEnd = matcher.end();
            if (amount == 0) {
                continue;
            }
            Suggestion suggestion = new Suggestion(display(label, header), amount);
            all.add(suggestion);
            boolean isAdult = ADULT.matcher(context).find();
            boolean excluded = NOT_REGULAR.matcher(header + " " + context).find()
                    || !isAdult && LIMITED_PERSON.matcher(header + " " + context).find();
            if (!excluded) {
                regular.add(suggestion);
                if (isAdult) {
                    adult.add(suggestion);
                }
            }
        }
        List<Suggestion> suggestions =
                new ArrayList<>(new LinkedHashSet<>(all)).stream().limit(MAX_SUGGESTIONS).toList();
        if (all.isEmpty() && !uncertain) {
            boolean free = FREE.matcher(text).find()
                    && !NOT_ALL_FREE.matcher(text).find()
                    && !NOT_REGULAR.matcher(text).find()
                    && !LIMITED_PERSON.matcher(text).find();
            return free ? new Fee(State.FREE, 0L, List.of(new Suggestion("무료", 0)), 0L) : UNREADABLE;
        }
        List<Suggestion> candidates = adult.isEmpty() ? regular : adult;
        if (uncertain || candidates.isEmpty()) {
            return new Fee(State.UNKNOWN, null, suggestions, null);
        }
        long lowest = candidates.stream().mapToLong(Suggestion::amount).min().orElseThrow();
        boolean single = candidates.stream().allMatch(candidate -> candidate.amount() == lowest);
        return new Fee(State.PAID, lowest, suggestions, single ? lowest : null);
    }

    private static Long amount(Matcher matcher) {
        try {
            BigDecimal total = BigDecimal.ZERO;
            if (matcher.group("man") != null) {
                total = number(matcher.group("man")).multiply(BigDecimal.valueOf(10_000));
            }
            if (matcher.group("chun") != null) {
                total = total.add(number(matcher.group("chun")).multiply(BigDecimal.valueOf(1_000)));
            } else if (matcher.group("won") != null) {
                total = total.add(number(matcher.group("won")));
            }
            long amount = total.longValueExact();
            return amount > MAX_AMOUNT ? null : amount;
        } catch (ArithmeticException exception) {
            return null;
        }
    }

    private static BigDecimal number(String digits) {
        return new BigDecimal(digits.replace(",", ""));
    }

    /**
     * 여러 금액에 걸리는 제목. "얼리버드: R석 3만원, S석 2만원"의 S석에도 "얼리버드"가 걸린다.
     * "학생: 5,000원"처럼 제목 바로 뒤가 금액이면 그 금액에만 걸리므로 남기지 않는다.
     */
    private static String header(String before, String current) {
        String header = current;
        int start = 0;
        for (String part : before.split("(?<=[:：\\]】〉\\n])")) {
            start += part.length();
            boolean last = start >= before.length();
            String trimmed = part.strip();
            Matcher bracket = HEADER.matcher(trimmed);
            if (bracket.find() && !trimmed.endsWith(")")) {
                header = bracket.group(1);
            } else if (trimmed.endsWith(":") || trimmed.endsWith("：")) {
                header = last ? "" : lastPart(trimmed.substring(0, trimmed.length() - 1));
            } else if (part.endsWith("\n") && !trimmed.replaceAll("[\\p{Punct}\\s]", "").isEmpty()
                    && !trimmed.startsWith("(")) {
                header = lastPart(trimmed);
            }
        }
        return header;
    }

    private static String label(String before) {
        String text = before.strip();
        boolean colon = text.endsWith(":") || text.endsWith("：");
        if (colon) {
            text = text.substring(0, text.length() - 1);
        }
        int colonAt = Math.max(text.lastIndexOf(':'), text.lastIndexOf('：'));
        // "13:00 공연"의 쌍점은 제목 표시가 아니지만 그 앞은 금액 이름으로도 필요 없다
        return lastPart(colonAt >= 0 ? text.substring(colonAt + 1) : text);
    }

    private static String lastPart(String text) {
        String stripped = text.strip().replaceAll("[)\\]】〉]+$", "");
        Matcher separator = SEPARATOR.matcher(stripped);
        int start = 0;
        while (separator.find()) {
            start = separator.end();
        }
        return stripped.substring(start).replaceAll("^[\\s,.·•*\\-~→+]+|[\\s,·•\\-~→+]+$", "");
    }

    /** 금액 바로 뒤의 글. 다음 금액이 구분 없이 이어지면 그 글은 다음 금액의 이름이다. */
    private static String after(String text, int end) {
        Matcher separator = SUFFIX_END.matcher(text);
        int until = separator.find(end) ? separator.start() : text.length();
        Matcher next = AMOUNT.matcher(text);
        return next.find(end) && next.start() < until ? "" : text.substring(end, until);
    }

    private static String display(String label, String header) {
        String text = header.isEmpty() || label.contains(header) ? label : (header + " " + label).strip();
        return text.isEmpty() ? null : AttractionSyncService.truncate(text, MAX_LABEL_LENGTH);
    }
}
