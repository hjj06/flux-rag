package com.fluxrag.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxrag.dto.ChatResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Distributed Redis query cache with O(1) per-tenant versioned invalidation.
 * Activated in `prod` profile (`fluxrag.cache.type=redis`).
 */
@Component
@ConditionalOnProperty(name = "fluxrag.cache.type", havingValue = "redis")
public class RedisQueryCache implements QueryCache {

    private static final Logger log = LoggerFactory.getLogger(RedisQueryCache.class);
    private static final Duration TTL = Duration.ofMinutes(10);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RedisQueryCache(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<ChatResponse> get(String tenantId, String cacheKey) {
        try {
            String key = buildDataKey(tenantId, cacheKey);
            String json = redisTemplate.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, ChatResponse.class));
        } catch (Exception exc) {
            log.warn("Redis cache get failed for tenant {}: {}", tenantId, exc.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public void put(String tenantId, String cacheKey, ChatResponse response) {
        try {
            String key = buildDataKey(tenantId, cacheKey);
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(key, json, TTL);
        } catch (Exception exc) {
            log.warn("Redis cache put failed for tenant {}: {}", tenantId, exc.getMessage());
        }
    }

    @Override
    public void evictTenant(String tenantId) {
        try {
            redisTemplate.opsForValue().increment(versionKey(tenantId));
        } catch (Exception exc) {
            log.warn("Redis tenant cache invalidation failed for {}: {}", tenantId, exc.getMessage());
        }
    }

    private String versionKey(String tenantId) {
        return "fluxrag:qcache:ver:" + tenantId;
    }

    private String buildDataKey(String tenantId, String cacheKey) {
        String ver = redisTemplate.opsForValue().get(versionKey(tenantId));
        String version = (ver == null || ver.isBlank()) ? "0" : ver;
        return "fluxrag:qcache:" + tenantId + ":v" + version + ":" + cacheKey;
    }
}
