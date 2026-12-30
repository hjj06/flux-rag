package com.fluxrag.service;

import com.fluxrag.cache.QueryCache;
import com.fluxrag.client.PythonEngineClient;
import com.fluxrag.config.FluxRagProperties;
import com.fluxrag.dto.PythonIngestRequest;
import com.fluxrag.dto.PythonIngestResponse;
import com.fluxrag.entity.DocumentStatus;
import com.fluxrag.entity.IngestTask;
import com.fluxrag.entity.RagDocument;
import com.fluxrag.entity.TaskStatus;
import com.fluxrag.repository.IngestTaskRepository;
import com.fluxrag.repository.RagDocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentHashMap.KeySetView;

/**
 * Executes the document ingestion state machine:
 * PENDING / RETRY_WAITING -> PARSING -> INDEXING -> READY
 * On failure: RETRY_WAITING (exponential backoff) -> DEAD_LETTER after maxRetries.
 *
 * Uses TransactionTemplate instead of self-invoked @Transactional methods so each
 * state transition commits in its own short DB transaction without holding connections
 * across remote Python HTTP calls.
 */
@Service
public class IngestTaskWorker {

    private static final Logger log = LoggerFactory.getLogger(IngestTaskWorker.class);

    private final IngestTaskRepository taskRepository;
    private final RagDocumentRepository documentRepository;
    private final PythonEngineClient pythonEngineClient;
    private final QueryCache queryCache;
    private final TransactionTemplate transactionTemplate;
    private final int baseBackoffSeconds;
    private final KeySetView<String, Boolean> inFlight = ConcurrentHashMap.newKeySet();

    public IngestTaskWorker(IngestTaskRepository taskRepository,
                            RagDocumentRepository documentRepository,
                            PythonEngineClient pythonEngineClient,
                            QueryCache queryCache,
                            TransactionTemplate transactionTemplate,
                            FluxRagProperties props) {
        this.taskRepository = taskRepository;
        this.documentRepository = documentRepository;
        this.pythonEngineClient = pythonEngineClient;
        this.queryCache = queryCache;
        this.transactionTemplate = transactionTemplate;
        this.baseBackoffSeconds = Math.max(0, props.worker().baseBackoffSeconds());
    }

    public void processTask(String taskId) {
        if (!inFlight.add(taskId)) {
            return;
        }
        try {
            Optional<IngestTask> optTask = claimTaskForParsing(taskId);
            if (optTask.isEmpty()) {
                return;
            }
            IngestTask task = optTask.get();
            RagDocument doc = documentRepository.findById(task.getDocId()).orElse(null);
            if (doc == null) {
                log.warn("Document {} disappeared before task {} ran", task.getDocId(), taskId);
                markTaskDeadLetter(taskId, "Associated document no longer exists");
                return;
            }

            try {
                PythonIngestRequest request = new PythonIngestRequest(
                        doc.getId(),
                        doc.getTenantId(),
                        doc.getFilename(),
                        doc.getFilePath(),
                        doc.getChunkStrategy()
                );
                updateStatus(taskId, doc.getId(), TaskStatus.INDEXING, DocumentStatus.INDEXING);
                PythonIngestResponse response = pythonEngineClient.ingest(request);
                markReady(taskId, doc.getId(), response);
                queryCache.evictTenant(doc.getTenantId());
                log.info("Task {} READY: doc={}, chunks={}, parseMs={}, indexMs={}",
                        taskId, doc.getFilename(), response.chunkCount(), response.parseMs(), response.indexMs());
            } catch (Exception exc) {
                log.warn("Task {} failed: {}", taskId, exc.getMessage());
                handleFailure(taskId, doc.getId(), exc.getMessage());
            }
        } finally {
            inFlight.remove(taskId);
        }
    }

    @Scheduled(fixedDelayString = "${fluxrag.worker.poll-interval-ms:1500}")
    public void pollRetryAndPendingTasks() {
        Instant now = Instant.now();
        List<IngestTask> retryDue = taskRepository.findByStatusAndNextRetryAtLessThanEqual(
                TaskStatus.RETRY_WAITING, now
        );
        for (IngestTask task : retryDue) {
            processTask(task.getId());
        }
        List<IngestTask> pending = taskRepository.findByStatus(TaskStatus.PENDING);
        for (IngestTask task : pending) {
            processTask(task.getId());
        }
    }

    private Optional<IngestTask> claimTaskForParsing(String taskId) {
        return transactionTemplate.execute(status -> {
            Optional<IngestTask> opt = taskRepository.findById(taskId);
            if (opt.isEmpty()) {
                return Optional.empty();
            }
            IngestTask task = opt.get();
            if (task.getStatus() != TaskStatus.PENDING && task.getStatus() != TaskStatus.RETRY_WAITING) {
                return Optional.empty();
            }
            if (task.getStatus() == TaskStatus.RETRY_WAITING
                    && task.getNextRetryAt() != null
                    && task.getNextRetryAt().isAfter(Instant.now())) {
                return Optional.empty();
            }
            Instant now = Instant.now();
            task.setStatus(TaskStatus.PARSING);
            task.setUpdatedAt(now);
            taskRepository.save(task);

            documentRepository.findById(task.getDocId()).ifPresent(doc -> {
                doc.setStatus(DocumentStatus.PARSING);
                doc.setUpdatedAt(now);
                documentRepository.save(doc);
            });
            return Optional.of(task);
        });
    }

    private void updateStatus(String taskId, String docId, TaskStatus taskStatus, DocumentStatus docStatus) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = Instant.now();
            taskRepository.findById(taskId).ifPresent(task -> {
                task.setStatus(taskStatus);
                task.setUpdatedAt(now);
                taskRepository.save(task);
            });
            documentRepository.findById(docId).ifPresent(doc -> {
                doc.setStatus(docStatus);
                doc.setUpdatedAt(now);
                documentRepository.save(doc);
            });
        });
    }

    private void markReady(String taskId, String docId, PythonIngestResponse response) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = Instant.now();
            taskRepository.findById(taskId).ifPresent(task -> {
                task.setStatus(TaskStatus.READY);
                task.setParseMs(response.parseMs());
                task.setIndexMs(response.indexMs());
                task.setErrorMessage(null);
                task.setNextRetryAt(null);
                task.setUpdatedAt(now);
                taskRepository.save(task);
            });
            documentRepository.findById(docId).ifPresent(doc -> {
                doc.setStatus(DocumentStatus.READY);
                doc.setChunkCount(response.chunkCount());
                doc.setUpdatedAt(now);
                documentRepository.save(doc);
            });
        });
    }

    private void handleFailure(String taskId, String docId, String errorMsg) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = Instant.now();
            String safeError = truncate(errorMsg == null ? "Unknown downstream error" : errorMsg, 1000);
            taskRepository.findById(taskId).ifPresent(task -> {
                int nextRetry = task.getRetryCount() + 1;
                task.setRetryCount(nextRetry);
                task.setErrorMessage(safeError);
                task.setUpdatedAt(now);

                if (nextRetry >= task.getMaxRetries()) {
                    task.setStatus(TaskStatus.DEAD_LETTER);
                    task.setNextRetryAt(null);
                    taskRepository.save(task);
                    documentRepository.findById(docId).ifPresent(doc -> {
                        doc.setStatus(DocumentStatus.DEAD_LETTER);
                        doc.setUpdatedAt(now);
                        documentRepository.save(doc);
                    });
                } else {
                    long backoffSec = baseBackoffSeconds == 0
                            ? 0L
                            : (long) (baseBackoffSeconds * Math.pow(2, nextRetry - 1));
                    task.setStatus(TaskStatus.RETRY_WAITING);
                    task.setNextRetryAt(now.plusSeconds(backoffSec));
                    taskRepository.save(task);
                    documentRepository.findById(docId).ifPresent(doc -> {
                        doc.setStatus(DocumentStatus.FAILED);
                        doc.setUpdatedAt(now);
                        documentRepository.save(doc);
                    });
                }
            });
        });
    }

    private void markTaskDeadLetter(String taskId, String reason) {
        transactionTemplate.executeWithoutResult(status ->
                taskRepository.findById(taskId).ifPresent(task -> {
                    task.setStatus(TaskStatus.DEAD_LETTER);
                    task.setErrorMessage(truncate(reason, 1000));
                    task.setNextRetryAt(null);
                    task.setUpdatedAt(Instant.now());
                    taskRepository.save(task);
                })
        );
    }

    private String truncate(String s, int maxLen) {
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
}
