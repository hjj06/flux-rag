package com.fluxrag.dto;

public record UploadResponse(
        boolean deduplicated,
        String message,
        DocumentResponse document,
        TaskResponse task
) {}
