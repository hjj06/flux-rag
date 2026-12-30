package com.fluxrag.service;

import com.fluxrag.cache.QueryCache;
import com.fluxrag.client.PythonEngineClient;
import com.fluxrag.config.FluxRagProperties;
import com.fluxrag.dto.DocumentResponse;
import com.fluxrag.dto.TaskResponse;
import com.fluxrag.dto.UploadResponse;
import com.fluxrag.entity.DocumentStatus;
import com.fluxrag.entity.IngestTask;
import com.fluxrag.entity.RagDocument;
import com.fluxrag.entity.TaskStatus;
import com.fluxrag.queue.TaskQueue;
import com.fluxrag.repository.IngestTaskRepository;
import com.fluxrag.repository.RagDocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".md", ".txt", ".pdf", ".docx");
    private static final Set<String> ALLOWED_STRATEGIES = Set.of("heading", "fixed");

    private final RagDocumentRepository documentRepository;
    private final IngestTaskRepository taskRepository;
    private final TaskQueue taskQueue;
    private final PythonEngineClient pythonEngineClient;
    private final QueryCache queryCache;
    private final Path uploadDir;
    private final Path sampleCorpusDir;
    private final int maxRetries;

    public DocumentService(RagDocumentRepository documentRepository,
                           IngestTaskRepository taskRepository,
                           TaskQueue taskQueue,
                           PythonEngineClient pythonEngineClient,
                           QueryCache queryCache,
                           FluxRagProperties props) {
        this.documentRepository = documentRepository;
        this.taskRepository = taskRepository;
        this.taskQueue = taskQueue;
        this.pythonEngineClient = pythonEngineClient;
        this.queryCache = queryCache;
        this.uploadDir = Path.of(props.storage().uploadDir()).toAbsolutePath().normalize();
        this.sampleCorpusDir = Path.of(props.sampleCorpusDir()).toAbsolutePath().normalize();
        this.maxRetries = Math.max(1, props.worker().maxRetries());
    }

    @Transactional
    public UploadResponse upload(String tenantId, String chunkStrategy, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        String originalFilename = sanitizeFilename(file.getOriginalFilename());
        String ext = extractExtension(originalFilename);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("不支持的文件类型: " + ext + "，仅支持 " + ALLOWED_EXTENSIONS);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException exc) {
            throw new IllegalStateException("读取上传文件失败", exc);
        }
        return ingestBytes(tenantId, chunkStrategy, originalFilename, bytes);
    }

    @Transactional
    public UploadResponse ingestBytes(String rawTenantId,
                                      String rawStrategy,
                                      String filename,
                                      byte[] bytes) {
        String tenantId = normalizeTenant(rawTenantId);
        String strategy = normalizeStrategy(rawStrategy);
        String sha256 = sha256Hex(bytes);

        Optional<RagDocument> existingOpt = documentRepository.findByTenantIdAndContentSha256(tenantId, sha256);
        if (existingOpt.isPresent()) {
            RagDocument existing = existingOpt.get();
            TaskResponse latestTask = taskRepository.findByDocId(existing.getId()).stream()
                    .max(Comparator.comparing(IngestTask::getCreatedAt))
                    .map(TaskResponse::from)
                    .orElse(null);
            return new UploadResponse(
                    true,
                    "检测到相同 SHA-256 文件指纹，已幂等跳过重复解析",
                    DocumentResponse.from(existing),
                    latestTask
            );
        }

        String docId = UUID.randomUUID().toString();
        String taskId = UUID.randomUUID().toString();
        Path storedPath = writeFile(tenantId, docId, filename, bytes);
        Instant now = Instant.now();

        RagDocument doc = new RagDocument();
        doc.setId(docId);
        doc.setTenantId(tenantId);
        doc.setFilename(filename);
        doc.setContentSha256(sha256);
        doc.setFilePath(storedPath.toString());
        doc.setFileSize(bytes.length);
        doc.setChunkStrategy(strategy);
        doc.setChunkCount(0);
        doc.setStatus(DocumentStatus.PENDING);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.save(doc);

        IngestTask task = new IngestTask();
        task.setId(taskId);
        task.setDocId(docId);
        task.setTenantId(tenantId);
        task.setFilename(filename);
        task.setStatus(TaskStatus.PENDING);
        task.setRetryCount(0);
        task.setMaxRetries(maxRetries);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        taskRepository.save(task);

        enqueueAfterCommit(taskId);

        return new UploadResponse(
                false,
                "文档已持久化并提交异步解析队列",
                DocumentResponse.from(doc),
                TaskResponse.from(task)
        );
    }

    @Transactional
    public List<UploadResponse> seedSampleCorpus(String rawTenantId, String rawStrategy) {
        if (!Files.isDirectory(sampleCorpusDir)) {
            throw new ResourceNotFoundException("未找到示例语料目录: " + sampleCorpusDir);
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(sampleCorpusDir)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".md"))
                    .sorted()
                    .toList();
        } catch (IOException exc) {
            throw new IllegalStateException("读取示例语料目录失败", exc);
        }

        List<UploadResponse> results = new ArrayList<>();
        for (Path p : files) {
            try {
                byte[] content = Files.readAllBytes(p);
                results.add(ingestBytes(rawTenantId, rawStrategy, p.getFileName().toString(), content));
            } catch (IOException exc) {
                log.warn("Failed to read sample file {}: {}", p, exc.getMessage());
            }
        }
        return results;
    }

    public List<DocumentResponse> listDocuments(String tenantId) {
        List<RagDocument> docs = (tenantId == null || tenantId.isBlank())
                ? documentRepository.findAllByOrderByCreatedAtDesc()
                : documentRepository.findByTenantIdOrderByCreatedAtDesc(tenantId.trim());
        return docs.stream().map(DocumentResponse::from).toList();
    }

    public List<TaskResponse> listTasks(String tenantId) {
        List<IngestTask> tasks = (tenantId == null || tenantId.isBlank())
                ? taskRepository.findAllByOrderByCreatedAtDesc()
                : taskRepository.findByTenantIdOrderByCreatedAtDesc(tenantId.trim());
        return tasks.stream().map(TaskResponse::from).toList();
    }

    @Transactional
    public TaskResponse replayTask(String taskId) {
        IngestTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("任务不存在: " + taskId));
        if (task.getStatus() != TaskStatus.DEAD_LETTER && task.getStatus() != TaskStatus.RETRY_WAITING) {
            throw new IllegalStateException("仅支持重放 DEAD_LETTER 或 RETRY_WAITING 状态的任务，当前状态: " + task.getStatus());
        }
        Instant now = Instant.now();
        task.setStatus(TaskStatus.PENDING);
        task.setRetryCount(0);
        task.setNextRetryAt(null);
        task.setErrorMessage(null);
        task.setUpdatedAt(now);
        taskRepository.save(task);

        documentRepository.findById(task.getDocId()).ifPresent(doc -> {
            doc.setStatus(DocumentStatus.PENDING);
            doc.setUpdatedAt(now);
            documentRepository.save(doc);
        });

        enqueueAfterCommit(task.getId());
        return TaskResponse.from(task);
    }

    @Transactional
    public void deleteDocument(String docId) {
        RagDocument doc = documentRepository.findById(docId)
                .orElseThrow(() -> new ResourceNotFoundException("文档不存在: " + docId));
        try {
            pythonEngineClient.deleteDocument(docId);
        } catch (Exception exc) {
            log.warn("Failed to remove document {} from Python index: {}", docId, exc.getMessage());
        }
        try {
            Files.deleteIfExists(Path.of(doc.getFilePath()));
        } catch (IOException exc) {
            log.warn("Failed to delete local file {}: {}", doc.getFilePath(), exc.getMessage());
        }
        taskRepository.deleteByDocId(docId);
        documentRepository.delete(doc);
        queryCache.evictTenant(doc.getTenantId());
    }

    private void enqueueAfterCommit(String taskId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    taskQueue.enqueue(taskId);
                }
            });
        } else {
            taskQueue.enqueue(taskId);
        }
    }

    private Path writeFile(String tenantId, String docId, String filename, byte[] bytes) {
        try {
            Path tenantDir = uploadDir.resolve(tenantId);
            Files.createDirectories(tenantDir);
            Path target = tenantDir.resolve(docId + "_" + filename);
            Files.write(target, bytes);
            return target;
        } catch (IOException exc) {
            throw new IllegalStateException("写入本地存储失败", exc);
        }
    }

    private String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) {
            return "document.txt";
        }
        String base = Path.of(name).getFileName().toString().trim();
        return base.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot).toLowerCase(Locale.ROOT);
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
    }

    private String normalizeStrategy(String strategy) {
        String s = (strategy == null || strategy.isBlank()) ? "heading" : strategy.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_STRATEGIES.contains(s)) {
            throw new IllegalArgumentException("不支持的切块策略: " + s + "，可选 heading / fixed");
        }
        return s;
    }

    private String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", exc);
        }
    }
}
