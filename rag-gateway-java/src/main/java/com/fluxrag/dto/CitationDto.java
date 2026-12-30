package com.fluxrag.dto;

public record CitationDto(
        int index,
        String chunkId,
        String docId,
        String filename,
        String sectionPath,
        double score,
        double bm25Score,
        double vectorScore,
        String snippet
) {}
