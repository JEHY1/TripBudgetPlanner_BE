package com.ssafy.planner.external;

import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import com.ssafy.planner.config.ChatProperties;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * OpenAI 호환 Chat Completions(SSAFY GMS 또는 OpenAI). 주소, 모델, 키는 설정으로만 정한다.
 * 관측(Observation)을 연결하지 않아 프롬프트와 답변이 지표나 로그로 나가지 않는다.
 */
public class OpenAiChatAiClient implements ChatAiClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAiChatAiClient.class);
    /** 추천 장소를 본문과 따로 받아 서버가 ID를 검증할 수 있게 한다. */
    private static final String ANSWER_SCHEMA = """
            {"type": "object", "additionalProperties": false, "required": ["answer", "places"],
             "properties": {
               "answer": {"type": "string"},
               "places": {"type": "array", "items": {
                 "type": "object", "additionalProperties": false, "required": ["id", "reason"],
                 "properties": {"id": {"type": "string"}, "reason": {"type": "string"}}}}}}
            """;

    /** 예: invalid_request_error, messages[3].content. 대문자, 공백, 하이픈, 슬래시가 든 값은 남기지 않는다. */
    private static final Pattern ERROR_IDENTIFIER =
            Pattern.compile("(?=.{1,64}\\z)[a-z0-9_]+(?:\\[\\d+])*(?:\\.[a-z0-9_]+(?:\\[\\d+])*)*");

    private final ChatProperties.Ai properties;
    private final OpenAiChatModel model;

    public OpenAiChatAiClient(ChatProperties.Ai properties) {
        this.properties = properties;
        this.model = properties.configured() ? createModel(properties) : null;
        if (model == null) {
            LOGGER.warn("Travel assistant is off: AI key is not configured");
        }
    }

    private static OpenAiChatModel createModel(ChatProperties.Ai properties) {
        try {
            return OpenAiChatModel.builder()
                    .options(OpenAiChatOptions.builder()
                            .baseUrl(properties.baseUrl().strip())
                            .apiKey(properties.apiKey().strip())
                            .model(properties.model().strip())
                            .timeout(properties.callTimeout())
                            .maxRetries(0)
                            .build())
                    .build();
        } catch (RuntimeException exception) {
            // 잘못된 주소 같은 설정 오류로 서버 전체가 멈추지 않게 챗봇만 끈다.
            LOGGER.error("Travel assistant is off: AI client setup failed: {}", exception.getClass().getName());
            return null;
        }
    }

    @Override
    public boolean available() {
        return model != null;
    }

    @Override
    public Reply complete(List<Message> messages, List<ToolDefinition> tools, boolean allowTools, Duration timeout) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .model(properties.model().strip())
                .timeout(timeout.compareTo(properties.callTimeout()) < 0 ? timeout : properties.callTimeout())
                .maxRetries(0)
                .store(false)
                .maxCompletionTokens(properties.maxCompletionTokens())
                .responseFormat(OpenAiChatModel.ResponseFormat.builder().jsonSchema(ANSWER_SCHEMA).strict(true).build());
        if (properties.sendsReasoningEffort()) {
            options.reasoningEffort(properties.reasoningEffort());
        }
        if (!tools.isEmpty()) {
            options.toolCallbacks(tools.stream().<ToolCallback>map(DefinitionOnly::new).toList());
            options.toolChoice(allowTools ? "auto" : "none");
        }
        ChatResponse response;
        try {
            response = model.call(new Prompt(messages, options.build()));
        } catch (OpenAIServiceException exception) {
            logRefusal(exception);
            throw new ChatAiException(ChatAiException.Kind.REFUSED, "HTTP_" + exception.statusCode());
        } catch (OpenAIIoException exception) {
            throw ioFailure(exception);
        } catch (RuntimeException exception) {
            throw new ChatAiException(
                    ChatAiException.Kind.INVALID_RESPONSE, exception.getClass().getSimpleName());
        }
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new ChatAiException(ChatAiException.Kind.INVALID_RESPONSE, "NO_CHOICES");
        }
        AssistantMessage message = response.getResult().getOutput();
        Usage usage = response.getMetadata().getUsage();
        return new Reply(message, tokens(usage.getPromptTokens()), tokens(usage.getCompletionTokens()));
    }

    /** 원인을 찾을 수 있게 오류 식별자만 남긴다. message와 본문에는 대화, 키, 주소가 들어 있을 수 있다. */
    private static void logRefusal(OpenAIServiceException exception) {
        LOGGER.warn("AI refused: status={} code={} type={} param={}", exception.statusCode(),
                identifier(exception::code), identifier(exception::type), identifier(exception::param));
    }

    /** 없으면 "-", 식별자 모양이 아니면 값 대신 "invalid". */
    private static String identifier(Supplier<Optional<String>> field) {
        try {
            return field.get().map(value -> ERROR_IDENTIFIER.matcher(value).matches() ? value : "invalid").orElse("-");
        } catch (RuntimeException exception) {
            // SDK는 문자열이 아닌 값을 읽을 때 예외를 던진다.
            return "invalid";
        }
    }

    /** 연결하지 못한 것과, 연결은 됐지만 시간이 넘은 것(이미 비용이 들었을 수 있음)을 나눈다. */
    private static ChatAiException ioFailure(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedIOException) {
                String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
                if (cause instanceof SocketTimeoutException && message.contains("connect")) {
                    return new ChatAiException(ChatAiException.Kind.REFUSED, "CONNECT_TIMEOUT");
                }
                return new ChatAiException(ChatAiException.Kind.TIMEOUT, "TIMEOUT");
            }
        }
        return new ChatAiException(ChatAiException.Kind.REFUSED, "IO");
    }

    private static int tokens(Integer value) {
        return value == null ? 0 : value;
    }

    /** 모델에 정의만 알려 준다. Spring AI가 직접 실행하는 경로는 쓰지 않는다. */
    private record DefinitionOnly(ToolDefinition definition) implements ToolCallback {
        @Override
        public ToolDefinition getToolDefinition() {
            return definition;
        }

        @Override
        public String call(String toolInput) {
            throw new UnsupportedOperationException("Tools run in ChatAnswerEngine");
        }
    }
}
