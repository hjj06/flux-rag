package com.fluxrag.dto;

import java.util.List;

public record PythonQueryResponse(
        String answer,
        String mode,
        String retrievalMode,
        String chunkStrategy,
        int retrievalMs,
        int generationMs,
        List<CitationDto> citations
) {}
