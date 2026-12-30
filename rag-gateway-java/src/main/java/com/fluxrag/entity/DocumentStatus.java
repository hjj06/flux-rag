package com.fluxrag.entity;

public enum DocumentStatus {
    PENDING,
    PARSING,
    INDEXING,
    READY,
    FAILED,
    DEAD_LETTER
}
