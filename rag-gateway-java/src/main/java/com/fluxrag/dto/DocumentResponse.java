package com.fluxrag.dto;

import com.fluxrag.entity.DocumentStatus;
import com.fluxrag.entity.RagDocument;

import java.time.Instant;

public record DocumentResponse(
        String id,
        String tenantId,
        String filename,
        String contentSha256,
        long fileSize,
        String chunkStrategy,
        int chunkCount,
        DocumentStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public static DocumentResponse from(RagDocument doc) {
        return new DocumentResponse(
                doc.getId(),
                doc.getTenantId(),
                doc.getFilename(),
                doc.getContentSha256(),
                doc.getFileSize(),
                doc.getChunkStrategy(),
                doc.getChunkCount(),
                doc.getStatus(),
                doc.getCreatedAt(),
                doc.getUpdatedAt()
        );
    }
}
