package com.fluxrag.entity;

public enum TaskStatus {
    PENDING,
    PARSING,
    INDEXING,
    READY,
    RETRY_WAITING,
    DEAD_LETTER
}
