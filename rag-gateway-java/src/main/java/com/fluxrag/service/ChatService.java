package com.fluxrag.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxrag.cache.QueryCache;
import com.fluxrag.client.PythonEngineClient;
import com.fluxrag.dto.*;
import com.fluxrag.entity.ChatLog;
import com.fluxrag.repository.ChatLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final TenantRateLimiter rateLimiter;
    private final QueryCache queryCache;
    private final PythonEngineClient pythonEngineClient;
    private final ChatLogRepository chatLogRepository;
    private final ObjectMapper objectMapper;

    public ChatService(TenantRateLimiter rateLimiter,
                       QueryCache queryCache,
                       PythonEngineClient pythonEngineClient,
                       ChatLogRepository chatLogRepository,
                       ObjectMapper objectMapper) {
        this.rateLimiter = rateLimiter;
        this.queryCache = queryCache;
        this.pythonEngineClient = pythonEngineClient;
        this.chatLogRepository = chatLogRepository;
        this.objectMapper = objectMapper;
    }

    public ChatResponse ask(ChatRequest request) {
        String tenantId = request.resolvedTenantId();
        if (!rateLimiter.tryConsume(tenantId)) {
            throw new RateLimitExceededException("租户 [" + tenantId + "] 请求过于频繁，请稍后重试");
        }

        String retrievalMode = request.resolvedRetrievalMode();
        String chunkStrategy = request.resolvedChunkStrategy();
        int topK = request.resolvedTopK();
        String question = request.question().trim();
        String cacheKey = retrievalMode + "|" + chunkStrategy + "|" + topK + "|" + question;

        long startMs = System.currentTimeMillis();
        Optional<ChatResponse> cached = queryCache.get(tenantId, cacheKey);
        if (cached.isPresent()) {
            ChatResponse hit = cached.get();
            long elapsed = System.currentTimeMillis() - startMs;
            ChatResponse response = new ChatResponse(
                    hit.answer(),
                    hit.answerMode(),
                    hit.retrievalMode(),
                    hit.chunkStrategy(),
                    true,
                    elapsed,
                    0,
                    0,
                    hit.citations()
            );
            saveLog(tenantId, question, response);
            return response;
        }

        PythonQueryResponse pyResp = pythonEngineClient.query(
                new PythonQueryRequest(tenantId, question, retrievalMode, chunkStrategy, topK)
        );
        long elapsed = System.currentTimeMillis() - startMs;
        List<CitationDto> citations = pyResp.citations() == null ? List.of() : pyResp.citations();

        ChatResponse response = new ChatResponse(
                pyResp.answer(),
                pyResp.mode(),
                pyResp.retrievalMode(),
                pyResp.chunkStrategy(),
                false,
                elapsed,
                pyResp.retrievalMs(),
                pyResp.generationMs(),
                citations
        );
        queryCache.put(tenantId, cacheKey, response);
        saveLog(tenantId, question, response);
        return response;
    }

    public List<ChatLog> history(String tenantId) {
        String resolved = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
        return chatLogRepository.findTop30ByTenantIdOrderByCreatedAtDesc(resolved);
    }

    private void saveLog(String tenantId, String question, ChatResponse response) {
        try {
            ChatLog entry = new ChatLog();
            entry.setId(UUID.randomUUID().toString());
            entry.setTenantId(tenantId);
            entry.setQuestion(question);
            entry.setAnswer(response.answer());
            entry.setRetrievalMode(response.retrievalMode());
            entry.setChunkStrategy(response.chunkStrategy());
            entry.setAnswerMode(response.answerMode());
            entry.setCacheHit(response.cacheHit());
            entry.setLatencyMs(response.totalLatencyMs());
            entry.setCitationsJson(objectMapper.writeValueAsString(response.citations()));
            entry.setCreatedAt(Instant.now());
            chatLogRepository.save(entry);
        } catch (JsonProcessingException exc) {
            log.warn("Failed to serialize citations JSON: {}", exc.getMessage());
        }
    }
}
