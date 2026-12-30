package com.fluxrag.controller;

import com.fluxrag.dto.TaskResponse;
import com.fluxrag.service.DocumentService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final DocumentService documentService;

    public TaskController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @GetMapping
    public List<TaskResponse> list(@RequestParam(value = "tenantId", required = false) String tenantId) {
        return documentService.listTasks(tenantId);
    }

    @PostMapping("/{taskId}/replay")
    public TaskResponse replay(@PathVariable String taskId) {
        return documentService.replayTask(taskId);
    }
}
