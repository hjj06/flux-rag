package com.fluxrag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fluxrag")
public record FluxRagProperties(
        QueueConfig queue,
        CacheConfig cache,
        PythonEngineConfig pythonEngine,
        StorageConfig storage,
        String sampleCorpusDir,
        WorkerConfig worker,
        RateLimitConfig rateLimit
) {
    public record QueueConfig(String type) {}
    public record CacheConfig(String type) {}
    public record PythonEngineConfig(String baseUrl, int connectTimeoutMs, int readTimeoutMs) {}
    public record StorageConfig(String uploadDir) {}
    public record WorkerConfig(int maxRetries, int baseBackoffSeconds, long pollIntervalMs) {}
    public record RateLimitConfig(int capacity, int refillPerMinute) {}
}
