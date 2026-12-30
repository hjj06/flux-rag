package com.fluxrag.dto;

public record PythonIngestRequest(
        String docId,
        String tenantId,
        String filename,
        String filePath,
        String chunkStrategy
) {}
