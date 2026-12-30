package com.fluxrag.cache;

import com.fluxrag.dto.ChatResponse;

import java.util.Optional;

public interface QueryCache {
    Optional<ChatResponse> get(String tenantId, String cacheKey);
    void put(String tenantId, String cacheKey, ChatResponse response);
    void evictTenant(String tenantId);
}
