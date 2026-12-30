package com.fluxrag.controller;

import com.fluxrag.dto.ChatRequest;
import com.fluxrag.dto.ChatResponse;
import com.fluxrag.entity.ChatLog;
import com.fluxrag.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        return chatService.ask(request);
    }

    @GetMapping("/history")
    public List<ChatLog> history(@RequestParam(value = "tenantId", defaultValue = "default") String tenantId) {
        return chatService.history(tenantId);
    }
}
