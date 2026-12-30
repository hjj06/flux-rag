package com.fluxrag.repository;

import com.fluxrag.entity.IngestTask;
import com.fluxrag.entity.TaskStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface IngestTaskRepository extends JpaRepository<IngestTask, String> {
    List<IngestTask> findByTenantIdOrderByCreatedAtDesc(String tenantId);
    List<IngestTask> findAllByOrderByCreatedAtDesc();
    List<IngestTask> findByDocId(String docId);
    List<IngestTask> findByStatus(TaskStatus status);
    List<IngestTask> findByStatusAndNextRetryAtLessThanEqual(TaskStatus status, Instant now);
    void deleteByDocId(String docId);
}
