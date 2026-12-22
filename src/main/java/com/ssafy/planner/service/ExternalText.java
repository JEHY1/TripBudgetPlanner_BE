package com.ssafy.planner.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/** 외부에서 온 글과 링크를 화면에 그대로 둘 수 있는 값으로 바꾼다. */
final class ExternalText {
    private static final int MAX_URL_LENGTH = 1000;
    private static final Pattern HIDDEN_CONTENT =
            Pattern.compile("(?is)<(script|style)\\b.*?</\\1\\s*>|<!--.*?-->");
    private static final Pattern LINE_BREAK = Pattern.compile("(?i)<br\\s*/?>|</(?:p|div|li|tr|h[1-6])\\s*>");
    /** "<이성산성>"이나 "<HAMLET>" 같은 제목은 태그가 아니다. HTML 요소 이름이거나 속성이 있는 것만 지운다. */
    private static final Pattern TAG = Pattern.compile(
            "(?i)</?(?:a|abbr|article|audio|b|base|big|blockquote|body|button|center|code|col|colgroup|dd|del|div|dl|dt|em"
                    + "|embed|font|footer|form|frame|frameset|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|label|li"
                    + "|link|main|mark|math|meta|noscript|object|ol|option|p|pre|s|script|section|select|small|span"
                    + "|strike|strong|style|sub|sup|svg|table|tbody|td|textarea|tfoot|th|thead|title|tr|tt|u|ul|video)"
                    + "(?:[\\s/][^<>]*)?>|<[a-z][^<>]*=[^<>]*>");

    private ExternalText() {
    }

    /** HTML을 없앤 글. 남은 꺾쇠는 모양이 비슷한 문자로 바꿔, 화면이 실수로 HTML로 넣어도 태그가 되지 않는다. */
    static String plain(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String text = value;
        // 제공처가 두 번 이스케이프해 보내는 값이 있다
        for (int i = 0; i < 3; i++) {
            String unescaped = HtmlUtils.htmlUnescape(text);
            if (unescaped.equals(text)) {
                break;
            }
            text = unescaped;
        }
        text = HIDDEN_CONTENT.matcher(text).replaceAll(" ");
        text = LINE_BREAK.matcher(text).replaceAll("\n");
        text = TAG.matcher(text).replaceAll("");
        text = text.replace('<', '〈').replace('>', '〉')
                .replace("\r", "\n")
                .replaceAll("[\\p{Cntrl}\\p{Cf}&&[^\n]]", " ")
                .replaceAll("[ \\u00A0\\u3000]+", " ")
                .replaceAll(" ?\n[ \n]*", "\n")
                .strip();
        return text.isEmpty() ? null : AttractionSyncService.truncate(text, maxLength).strip();
    }

    /** 한 줄로 쓰는 이름. */
    static String plainLine(String value, int maxLength) {
        String text = plain(value, Integer.MAX_VALUE);
        return text == null ? null : AttractionSyncService.truncate(text.replace('\n', ' '), maxLength).strip();
    }

    /** http와 https 주소만 남긴다. 그 밖의 주소와 읽을 수 없는 주소는 null이다. 서버는 이 주소를 열지 않는다. */
    static String webUrl(String value) {
        if (value == null) {
            return null;
        }
        String text = HtmlUtils.htmlUnescape(value).strip();
        try {
            URI uri = new URI(text);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null
                    || uri.getUserInfo() != null || text.matches("(?s).*[\"'<>`\\\\].*")) {
                return null;
            }
            String url = uri.toASCIIString();
            return url.length() > MAX_URL_LENGTH ? null : url;
        } catch (URISyntaxException exception) {
            return null;
        }
    }
}
