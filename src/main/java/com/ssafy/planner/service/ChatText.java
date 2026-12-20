package com.ssafy.planner.service;

import java.util.regex.Pattern;

/** 모델과 사용자가 쓴 글을 저장하거나 화면에 보내기 전에 일반 텍스트로 다듬는다. */
final class ChatText {
    private static final Pattern URL =
            Pattern.compile("(?i)(?:\\b[a-z][a-z0-9+.-]{1,20}://|\\bwww\\.|\\bjavascript:)[^\\s)\\]>\"'가-힣]*");
    /** [글자](주소) 모양의 링크는 글자만 남긴다. */
    private static final Pattern MARKDOWN_LINK = Pattern.compile("!?\\[([^\\[\\]]{0,200})]\\([^()\\s]{0,500}\\)");
    private static final Pattern MARKDOWN_MARKS = Pattern.compile("\\*\\*|__|`+|(?m)^#{1,6} +");
    /** 줄바꿈을 뺀 제어 문자와, 보이지 않거나 글의 방향을 바꾸는 문자. */
    private static final Pattern CONTROL = Pattern.compile(
            "[\\p{Cntrl}&&[^\n]]|[\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]");

    private ChatText() {
    }

    static String answer(String text, int maxLength) {
        String plain = CONTROL.matcher(text.replace("\r\n", "\n").replace('\t', ' ')).replaceAll("");
        plain = MARKDOWN_LINK.matcher(plain).replaceAll("$1");
        plain = URL.matcher(plain).replaceAll("");
        plain = MARKDOWN_MARKS.matcher(plain).replaceAll("");
        return truncate(plain.replaceAll("\n{3,}", "\n\n").strip(), maxLength);
    }

    static String singleLine(String text, int maxLength) {
        return truncate(answer(text, Integer.MAX_VALUE).replaceAll("\\s+", " "), maxLength);
    }

    /** 이모지 같은 글자가 반으로 잘리지 않게 자른다. */
    static String truncate(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).stripTrailing() + "…";
    }
}
