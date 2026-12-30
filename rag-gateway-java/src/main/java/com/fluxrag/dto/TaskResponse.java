package com.fluxrag.dto;

import com.fluxrag.entity.IngestTask;
import com.fluxrag.entity.TaskStatus;

import java.time.Instant;

public record TaskResponse(
        String id,
        String docId,
        String tenantId,
        String filename,
        TaskStatus status,
        int retryCount,
        int maxRetries,
        Instant nextRetryAt,
        String errorMessage,
        Integer parseMs,
        Integer indexMs,
        Instant createdAt,
        Instant updatedAt
) {
    public static TaskResponse from(IngestTask task) {
        return new TaskResponse(
                task.getId(),
                task.getDocId(),
                task.getTenantId(),
                task.getFilename(),
                task.getStatus(),
                task.getRetryCount(),
                task.getMaxRetries(),
                task.getNextRetryAt(),
                task.getErrorMessage(),
                task.getParseMs(),
                task.getIndexMs(),
                task.getCreatedAt(),
                task.getUpdatedAt()
        );
    }
}
