package com.fluxrag;

import com.fluxrag.config.FluxRagProperties;
import com.fluxrag.service.TenantRateLimiter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TenantRateLimiterTest {

    @Test
    void enforcesBucketCapacityPerTenantIndependently() {
        FluxRagProperties props = new FluxRagProperties(
                new FluxRagProperties.QueueConfig("local"),
                new FluxRagProperties.CacheConfig("local"),
                new FluxRagProperties.PythonEngineConfig("http://localhost:8001", 1000, 1000),
                new FluxRagProperties.StorageConfig("./target/tmp"),
                "../sample-corpus",
                new FluxRagProperties.WorkerConfig(3, 1, 1000),
                new FluxRagProperties.RateLimitConfig(2, 60)
        );
        TenantRateLimiter limiter = new TenantRateLimiter(props);

        assertThat(limiter.tryConsume("tenant-a")).isTrue();
        assertThat(limiter.tryConsume("tenant-a")).isTrue();
        assertThat(limiter.tryConsume("tenant-a")).isFalse();

        // Separate tenant retains its own quota.
        assertThat(limiter.tryConsume("tenant-b")).isTrue();
    }
}
