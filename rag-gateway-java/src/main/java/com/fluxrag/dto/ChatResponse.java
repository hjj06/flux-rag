package com.fluxrag.dto;

import java.util.List;

public record ChatResponse(
        String answer,
        String answerMode,
        String retrievalMode,
        String chunkStrategy,
        boolean cacheHit,
        long totalLatencyMs,
        int retrievalMs,
        int generationMs,
        List<CitationDto> citations
) {}
