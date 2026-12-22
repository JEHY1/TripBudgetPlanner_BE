package com.ssafy.planner.controller;

import com.ssafy.planner.dto.ChatConversationPageResponse;
import com.ssafy.planner.dto.ChatMessagePageResponse;
import com.ssafy.planner.dto.ChatMessageRequest;
import com.ssafy.planner.dto.ChatMessageResultResponse;
import com.ssafy.planner.dto.ChatStatusResponse;
import com.ssafy.planner.security.AuthPrincipal;
import com.ssafy.planner.service.ChatService;
import com.ssafy.planner.service.RequestValues;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {
    private final ChatService chatService;

    ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/status")
    ChatStatusResponse status(@AuthenticationPrincipal AuthPrincipal principal) {
        return chatService.status(principal.userId());
    }

    @PostMapping("/messages")
    ResponseEntity<ChatMessageResultResponse> ask(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ChatMessageRequest request) {
        ChatService.AskResult result = chatService.ask(principal.userId(), idempotencyKey, request);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (result.replayed()) {
            response.header("Idempotency-Replayed", "true");
        }
        return response.body(result.body());
    }

    @GetMapping("/conversations")
    ChatConversationPageResponse conversations(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(required = false) String tripId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return chatService.listConversations(principal.userId(), tripId, cursor, limit);
    }

    @DeleteMapping("/conversations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteConversations(@AuthenticationPrincipal AuthPrincipal principal) {
        chatService.deleteAllConversations(principal.userId());
    }

    @DeleteMapping("/conversations/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteConversation(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String conversationId) {
        chatService.deleteConversation(principal.userId(), RequestValues.parsePathId(conversationId));
    }

    @GetMapping("/conversations/{conversationId}/messages")
    ChatMessagePageResponse messages(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String conversationId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return chatService.listMessages(
                principal.userId(), RequestValues.parsePathId(conversationId), cursor, limit);
    }
}
