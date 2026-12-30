package com.fluxrag.dto;

public record PythonIngestResponse(
        String docId,
        String tenantId,
        int chunkCount,
        String strategy,
        int parseMs,
        int indexMs
) {}
