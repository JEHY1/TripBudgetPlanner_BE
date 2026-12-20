package com.ssafy.planner.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 앱 사용 안내문(chat/app-guide.md). 챗봇은 여기 있는 기능만 설명한다. 화면이나 기능이 바뀌면 이 파일도 고친다. */
@Component
class ChatHelp {
    private final Map<String, String> sections = new LinkedHashMap<>();

    ChatHelp() {
        String text;
        try {
            text = new ClassPathResource("chat/app-guide.md").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        String[] parts = text.replace("\r\n", "\n").split("(?m)^## ");
        for (int i = 1; i < parts.length; i++) {
            int end = parts[i].indexOf('\n');
            sections.put(parts[i].substring(0, end).strip(), parts[i].substring(end).strip());
        }
    }

    List<String> topics() {
        return List.copyOf(sections.keySet());
    }

    /** 모르는 주제면 null. */
    String find(String topic) {
        return sections.get(topic);
    }
}
