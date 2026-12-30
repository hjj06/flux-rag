package com.fluxrag.service;

import com.fluxrag.config.FluxRagProperties;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-tenant Token Bucket rate limiter allowing controlled bursts
 * while enforcing long-term average throughput.
 */
@Component
public class TenantRateLimiter {

    private final int capacity;
    private final double refillPerNano;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TenantRateLimiter(FluxRagProperties props) {
        this.capacity = Math.max(1, props.rateLimit().capacity());
        double refillPerSec = Math.max(1.0, props.rateLimit().refillPerMinute()) / 60.0;
        this.refillPerNano = refillPerSec / 1_000_000_000.0;
    }

    public boolean tryConsume(String tenantId) {
        String key = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, System.nanoTime()));
        return bucket.tryAcquire(capacity, refillPerNano, System.nanoTime());
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos;

        Bucket(double initialTokens, long nowNanos) {
            this.tokens = initialTokens;
            this.lastRefillNanos = nowNanos;
        }

        synchronized boolean tryAcquire(int capacity, double refillPerNano, long nowNanos) {
            long elapsed = Math.max(0L, nowNanos - lastRefillNanos);
            tokens = Math.min(capacity, tokens + elapsed * refillPerNano);
            lastRefillNanos = nowNanos;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
