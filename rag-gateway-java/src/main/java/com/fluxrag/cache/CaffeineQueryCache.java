package com.fluxrag.cache;

import com.fluxrag.dto.ChatResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

@Component
@ConditionalOnProperty(name = "fluxrag.cache.type", havingValue = "local", matchIfMissing = true)
public class CaffeineQueryCache implements QueryCache {

    private final Cache<String, ChatResponse> cache = Caffeine.newBuilder()
            .maximumSize(1000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();

    @Override
    public Optional<ChatResponse> get(String tenantId, String cacheKey) {
        return Optional.ofNullable(cache.getIfPresent(composeKey(tenantId, cacheKey)));
    }

    @Override
    public void put(String tenantId, String cacheKey, ChatResponse response) {
        cache.put(composeKey(tenantId, cacheKey), response);
    }

    @Override
    public void evictTenant(String tenantId) {
        String prefix = tenantId + "::";
        cache.asMap().keySet().removeIf(k -> k.startsWith(prefix));
    }

    private String composeKey(String tenantId, String cacheKey) {
        return tenantId + "::" + cacheKey;
    }
}
