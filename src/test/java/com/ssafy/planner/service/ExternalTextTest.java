package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ExternalTextTest {
    @Test
    void removesHtmlButKeepsAngleBracketTitles() {
        // 제공처가 두 번 이스케이프해 보내는 제목
        assertEquals("〈이성산성〉 '밤'", ExternalText.plainLine("&amp;lt;이성산성&amp;gt; &amp;#39;밤&amp;#39;", 200));
        assertEquals("R석 5만원\nS석 3만원", ExternalText.plain("<p>R석 <b>5만원</b><br/>S석 3만원</p>", 200));
        assertEquals("무료", ExternalText.plain("&lt;script&gt;alert(1)&lt;/script&gt;무료<img src=x onerror=alert(1)>", 200));
        assertNull(ExternalText.plain(" <br> ", 200));
        assertEquals("가나", ExternalText.plainLine("가나다", 2));
    }

    @Test
    void neverLeavesABracketThatCouldBecomeATag() {
        String text = ExternalText.plain("<scr<b>ipt>alert(1)</scr</b>ipt> <svg/onload=x> a<b", 200);

        assertFalse(text.contains("<") || text.contains(">"));
    }

    @Test
    void keepsWebLinks() {
        assertEquals("https://www.ticketlink.co.kr/product/67682",
                ExternalText.webUrl(" https://www.ticketlink.co.kr/product/67682 "));
        assertEquals("http://example.com/a?b=1&c=2", ExternalText.webUrl("http://example.com/a?b=1&amp;c=2"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", "javascript:alert(1)", "data:text/html,x", "ftp://example.com/a", "//example.com", "www.example.com",
            "https://user:pw@example.com/", "https://example.com/\"onclick=x", "java\nscript:alert(1)", "https:///a"})
    void dropsEverythingElse(String url) {
        assertNull(ExternalText.webUrl(url));
    }
}
