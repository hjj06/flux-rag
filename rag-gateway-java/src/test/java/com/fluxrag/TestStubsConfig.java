package com.fluxrag;

import com.fluxrag.client.PythonEngineClient;
import com.fluxrag.dto.PythonIngestRequest;
import com.fluxrag.dto.PythonIngestResponse;
import com.fluxrag.dto.PythonQueryRequest;
import com.fluxrag.dto.PythonQueryResponse;
import com.fluxrag.queue.TaskQueue;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Lightweight test stubs replacing Mockito mocks so integration tests run
 * deterministically on JDK 25 without ByteBuddy dynamic self-attachment.
 */
@TestConfiguration
public class TestStubsConfig {

    @Bean
    @Primary
    public StubPythonEngineClient stubPythonEngineClient() {
        return new StubPythonEngineClient();
    }

    @Bean
    @Primary
    public RecordingTaskQueue recordingTaskQueue() {
        return new RecordingTaskQueue();
    }

    public static class StubPythonEngineClient extends PythonEngineClient {
        private Function<PythonIngestRequest, PythonIngestResponse> ingestHandler =
                req -> new PythonIngestResponse(req.docId(), req.tenantId(), 1, req.chunkStrategy(), 1, 1);
        private Function<PythonQueryRequest, PythonQueryResponse> queryHandler =
                req -> new PythonQueryResponse("stub", "offline-extractive", req.retrievalMode(), req.chunkStrategy(), 1, 1, List.of());
        private final AtomicInteger queryCalls = new AtomicInteger();

        public StubPythonEngineClient() {
            super(null);
        }

        public void setIngestHandler(Function<PythonIngestRequest, PythonIngestResponse> handler) {
            this.ingestHandler = handler;
        }

        public void setQueryHandler(Function<PythonQueryRequest, PythonQueryResponse> handler) {
            this.queryHandler = handler;
        }

        public int getQueryCalls() {
            return queryCalls.get();
        }

        public void reset() {
            queryCalls.set(0);
            ingestHandler = req -> new PythonIngestResponse(req.docId(), req.tenantId(), 1, req.chunkStrategy(), 1, 1);
        }

        @Override
        public Map<String, Object> health() {
            return Map.of("status", "UP");
        }

        @Override
        public PythonIngestResponse ingest(PythonIngestRequest request) {
            return ingestHandler.apply(request);
        }

        @Override
        public void deleteDocument(String docId) {
            // no-op
        }

        @Override
        public PythonQueryResponse query(PythonQueryRequest request) {
            queryCalls.incrementAndGet();
            return queryHandler.apply(request);
        }

        @Override
        public Map<String, Object> runEval() {
            return Map.of("datasetSize", 18);
        }
    }

    public static class RecordingTaskQueue implements TaskQueue {
        private final List<String> enqueuedTaskIds = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void enqueue(String taskId) {
            enqueuedTaskIds.add(taskId);
        }

        public List<String> getEnqueuedTaskIds() {
            return List.copyOf(enqueuedTaskIds);
        }

        public void clear() {
            enqueuedTaskIds.clear();
        }
    }
}
