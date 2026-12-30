package com.fluxrag;

import com.fluxrag.dto.PythonIngestResponse;
import com.fluxrag.dto.TaskResponse;
import com.fluxrag.dto.UploadResponse;
import com.fluxrag.entity.DocumentStatus;
import com.fluxrag.entity.TaskStatus;
import com.fluxrag.repository.IngestTaskRepository;
import com.fluxrag.repository.RagDocumentRepository;
import com.fluxrag.service.DocumentService;
import com.fluxrag.service.IngestTaskWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestStubsConfig.class)
class DocumentIdempotencyAndStateMachineTest {

    @Autowired
    private DocumentService documentService;

    @Autowired
    private IngestTaskWorker ingestTaskWorker;

    @Autowired
    private RagDocumentRepository documentRepository;

    @Autowired
    private IngestTaskRepository taskRepository;

    @Autowired
    private TestStubsConfig.StubPythonEngineClient pythonEngineClient;

    @Autowired
    private TestStubsConfig.RecordingTaskQueue taskQueue;

    @BeforeEach
    void setUp() {
        taskRepository.deleteAll();
        documentRepository.deleteAll();
        pythonEngineClient.reset();
        taskQueue.clear();
    }

    @Test
    void duplicateUploadWithSameSha256ShouldBeDeduplicated() {
        byte[] content = "# Redis\n布隆过滤器防穿透".getBytes(StandardCharsets.UTF_8);

        UploadResponse first = documentService.ingestBytes("t1", "heading", "redis.md", content);
        UploadResponse second = documentService.ingestBytes("t1", "heading", "redis-copy.md", content);

        assertThat(first.deduplicated()).isFalse();
        assertThat(second.deduplicated()).isTrue();
        assertThat(second.document().id()).isEqualTo(first.document().id());
        assertThat(documentRepository.count()).isEqualTo(1);
        assertThat(taskRepository.count()).isEqualTo(1);
        assertThat(taskQueue.getEnqueuedTaskIds()).containsExactly(first.task().id());
    }

    @Test
    void workerShouldTransitionPendingToReadyOnSuccess() {
        pythonEngineClient.setIngestHandler(req ->
                new PythonIngestResponse(req.docId(), req.tenantId(), 7, "heading", 5, 18));

        UploadResponse upload = documentService.ingestBytes(
                "t1", "heading", "jvm.md", "# JVM\nG1 Region RSet".getBytes(StandardCharsets.UTF_8)
        );

        ingestTaskWorker.processTask(upload.task().id());

        var task = taskRepository.findById(upload.task().id()).orElseThrow();
        var doc = documentRepository.findById(upload.document().id()).orElseThrow();
        assertThat(task.getStatus()).isEqualTo(TaskStatus.READY);
        assertThat(task.getParseMs()).isEqualTo(5);
        assertThat(task.getIndexMs()).isEqualTo(18);
        assertThat(doc.getStatus()).isEqualTo(DocumentStatus.READY);
        assertThat(doc.getChunkCount()).isEqualTo(7);
    }

    @Test
    void repeatedFailureShouldEnterDeadLetterAndReplayRecoversToReady() {
        pythonEngineClient.setIngestHandler(req -> {
            throw new RestClientException("Python engine timeout");
        });

        UploadResponse upload = documentService.ingestBytes(
                "t1", "heading", "mq.md", "# MQ\nDLQ retry".getBytes(StandardCharsets.UTF_8)
        );
        String taskId = upload.task().id();

        ingestTaskWorker.processTask(taskId);
        assertThat(taskRepository.findById(taskId).orElseThrow().getStatus()).isEqualTo(TaskStatus.RETRY_WAITING);

        ingestTaskWorker.processTask(taskId);
        assertThat(taskRepository.findById(taskId).orElseThrow().getStatus()).isEqualTo(TaskStatus.RETRY_WAITING);

        ingestTaskWorker.processTask(taskId);
        var deadTask = taskRepository.findById(taskId).orElseThrow();
        assertThat(deadTask.getStatus()).isEqualTo(TaskStatus.DEAD_LETTER);
        assertThat(deadTask.getRetryCount()).isEqualTo(3);
        assertThat(documentRepository.findById(upload.document().id()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.DEAD_LETTER);

        // Downstream recovers; replay resets task and worker succeeds.
        pythonEngineClient.setIngestHandler(req ->
                new PythonIngestResponse(req.docId(), req.tenantId(), 4, "heading", 2, 9));

        TaskResponse replayed = documentService.replayTask(taskId);
        assertThat(replayed.status()).isEqualTo(TaskStatus.PENDING);
        assertThat(replayed.retryCount()).isZero();

        ingestTaskWorker.processTask(taskId);
        assertThat(taskRepository.findById(taskId).orElseThrow().getStatus()).isEqualTo(TaskStatus.READY);
        assertThat(documentRepository.findById(upload.document().id()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.READY);
    }
}
