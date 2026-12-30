package com.fluxrag.repository;

import com.fluxrag.entity.ChatLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChatLogRepository extends JpaRepository<ChatLog, String> {
    List<ChatLog> findTop30ByTenantIdOrderByCreatedAtDesc(String tenantId);
}
