package com.fluxrag.repository;

import com.fluxrag.entity.RagDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RagDocumentRepository extends JpaRepository<RagDocument, String> {
    Optional<RagDocument> findByTenantIdAndContentSha256(String tenantId, String contentSha256);
    List<RagDocument> findByTenantIdOrderByCreatedAtDesc(String tenantId);
    List<RagDocument> findAllByOrderByCreatedAtDesc();
}
