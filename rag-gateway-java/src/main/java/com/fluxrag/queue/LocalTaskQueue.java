package com.fluxrag.queue;

import com.fluxrag.service.IngestTaskWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;

/**
 * Local zero-dependency async queue backed by a bounded ThreadPoolTaskExecutor
 * and DB-persisted task states (with scheduled retry/recovery polling).
 */
@Component
@ConditionalOnProperty(name = "fluxrag.queue.type", havingValue = "local", matchIfMissing = true)
public class LocalTaskQueue implements TaskQueue {

    private static final Logger log = LoggerFactory.getLogger(LocalTaskQueue.class);

    private final Executor ingestExecutor;
    private final IngestTaskWorker worker;

    public LocalTaskQueue(@Qualifier("ingestExecutor") Executor ingestExecutor,
                          @Lazy IngestTaskWorker worker) {
        this.ingestExecutor = ingestExecutor;
        this.worker = worker;
    }

    @Override
    public void enqueue(String taskId) {
        log.debug("Dispatching task {} to local async executor", taskId);
        ingestExecutor.execute(() -> worker.processTask(taskId));
    }
}
