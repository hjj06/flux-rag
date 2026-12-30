package com.fluxrag;

import com.fluxrag.cache.QueryCache;
import com.fluxrag.dto.ChatRequest;
import com.fluxrag.dto.ChatResponse;
import com.fluxrag.dto.CitationDto;
import com.fluxrag.dto.PythonQueryResponse;
import com.fluxrag.repository.ChatLogRepository;
import com.fluxrag.service.ChatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestStubsConfig.class)
class ChatServiceCacheTest {

    @Autowired
    private ChatService chatService;

    @Autowired
    private QueryCache queryCache;

    @Autowired
    private ChatLogRepository chatLogRepository;

    @Autowired
    private TestStubsConfig.StubPythonEngineClient pythonEngineClient;

    @BeforeEach
    void setUp() {
        chatLogRepository.deleteAll();
        queryCache.evictTenant("cache-tenant");
        pythonEngineClient.reset();
    }

    @Test
    void secondIdenticalQueryHitsCacheAndEvictClearsIt() {
        pythonEngineClient.setQueryHandler(req ->
                new PythonQueryResponse(
                        "使用布隆过滤器拦截 [1]",
                        "offline-extractive",
                        "hybrid",
                        "heading",
                        4,
                        1,
                        List.of(new CitationDto(1, "c1", "d1", "01_redis_caching.md", "缓存穿透", 0.04, 8.2, 0.72, "snippet"))
                ));

        ChatRequest req = new ChatRequest("cache-tenant", "如何防止缓存穿透？", "hybrid", "heading", 5);
        ChatResponse first = chatService.ask(req);
        ChatResponse second = chatService.ask(req);

        assertThat(first.cacheHit()).isFalse();
        assertThat(second.cacheHit()).isTrue();
        assertThat(second.answer()).isEqualTo(first.answer());
        assertThat(pythonEngineClient.getQueryCalls()).isEqualTo(1);

        queryCache.evictTenant("cache-tenant");
        ChatResponse third = chatService.ask(req);
        assertThat(third.cacheHit()).isFalse();
        assertThat(pythonEngineClient.getQueryCalls()).isEqualTo(2);
        assertThat(chatLogRepository.count()).isEqualTo(3);
    }
}
