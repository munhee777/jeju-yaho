package org.example.hotelbooking.domain.chat.controller;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.chat.dto.ChatRequest;
import org.example.hotelbooking.domain.chat.service.ChatService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
public class ChatController {

    private static final int MAX_MESSAGE_LENGTH = 500;

    private final ChatService chatService;

    @PostMapping
    public Map<String, String> chatWithAI(@RequestBody ChatRequest request) {
        String userMessage = request.message();

        if (userMessage == null || userMessage.trim().isEmpty()) {
            return Map.of("response", "메시지를 입력해 주세요.");
        }
        if (userMessage.length() > MAX_MESSAGE_LENGTH) {
            return Map.of("response", "메시지는 " + MAX_MESSAGE_LENGTH + "자 이내로 입력해 주세요.");
        }

        // AI 응답 받아오기
        String aiResponse = chatService.chat(userMessage, request.history());

        return Map.of("response", aiResponse);
    }
}