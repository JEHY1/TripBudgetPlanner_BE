package com.ssafy.planner.external;

import java.time.Duration;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 챗봇이 쓰는 AI 모델. 한 번에 호출 한 번만 하고 도구는 실행하지 않는다(실행은 서버의 챗봇 코드가 한다). */
public interface ChatAiClient {
    /** 키와 주소가 있어 부를 수 있는지. */
    boolean available();

    /** 실패하면 {@link ChatAiException}. allowTools가 false면 모델은 도구를 부르지 않고 답해야 한다. */
    Reply complete(List<Message> messages, List<ToolDefinition> tools, boolean allowTools, Duration timeout);

    record Reply(AssistantMessage message, int promptTokens, int completionTokens) {
    }
}
