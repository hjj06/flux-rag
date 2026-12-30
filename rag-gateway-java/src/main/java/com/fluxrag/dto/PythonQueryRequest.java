package com.fluxrag.dto;

public record PythonQueryRequest(
        String tenantId,
        String question,
        String retrievalMode,
        String chunkStrategy,
        int topK
) {}
