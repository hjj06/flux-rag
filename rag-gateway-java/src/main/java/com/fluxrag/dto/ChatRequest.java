package com.fluxrag.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record ChatRequest(
        String tenantId,
        @NotBlank(message = "问题不能为空") String question,
        String retrievalMode,
        String chunkStrategy,
        @Min(1) @Max(10) Integer topK
) {
    public String resolvedTenantId() {
        return (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
    }

    public String resolvedRetrievalMode() {
        return (retrievalMode == null || retrievalMode.isBlank()) ? "hybrid" : retrievalMode.trim();
    }

    public String resolvedChunkStrategy() {
        return (chunkStrategy == null || chunkStrategy.isBlank()) ? "heading" : chunkStrategy.trim();
    }

    public int resolvedTopK() {
        return topK == null ? 5 : topK;
    }
}
