package com.fluxrag.controller;

import com.fluxrag.dto.DocumentResponse;
import com.fluxrag.dto.UploadResponse;
import com.fluxrag.service.DocumentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping
    public ResponseEntity<UploadResponse> upload(
            @RequestParam(value = "tenantId", defaultValue = "default") String tenantId,
            @RequestParam(value = "chunkStrategy", defaultValue = "heading") String chunkStrategy,
            @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(documentService.upload(tenantId, chunkStrategy, file));
    }

    @PostMapping("/seed-sample")
    public ResponseEntity<List<UploadResponse>> seedSample(
            @RequestParam(value = "tenantId", defaultValue = "default") String tenantId,
            @RequestParam(value = "chunkStrategy", defaultValue = "heading") String chunkStrategy) {
        return ResponseEntity.ok(documentService.seedSampleCorpus(tenantId, chunkStrategy));
    }

    @GetMapping
    public List<DocumentResponse> list(@RequestParam(value = "tenantId", required = false) String tenantId) {
        return documentService.listDocuments(tenantId);
    }

    @DeleteMapping("/{docId}")
    public ResponseEntity<Map<String, String>> delete(@PathVariable String docId) {
        documentService.deleteDocument(docId);
        return ResponseEntity.ok(Map.of("docId", docId, "status", "DELETED"));
    }
}
