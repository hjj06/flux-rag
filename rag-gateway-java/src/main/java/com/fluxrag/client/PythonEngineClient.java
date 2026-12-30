package com.fluxrag.client;

import com.fluxrag.dto.PythonIngestRequest;
import com.fluxrag.dto.PythonIngestResponse;
import com.fluxrag.dto.PythonQueryRequest;
import com.fluxrag.dto.PythonQueryResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class PythonEngineClient {

    private final RestClient restClient;

    public PythonEngineClient(RestClient pythonEngineRestClient) {
        this.restClient = pythonEngineRestClient;
    }

    public Map<String, Object> health() {
        return restClient.get()
                .uri("/health")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public PythonIngestResponse ingest(PythonIngestRequest request) {
        return restClient.post()
                .uri("/internal/ingest")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(PythonIngestResponse.class);
    }

    public void deleteDocument(String docId) {
        restClient.delete()
                .uri("/internal/documents/{docId}", docId)
                .retrieve()
                .toBodilessEntity();
    }

    public PythonQueryResponse query(PythonQueryRequest request) {
        return restClient.post()
                .uri("/internal/query")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(PythonQueryResponse.class);
    }

    public Map<String, Object> runEval() {
        return restClient.post()
                .uri("/internal/eval/run")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }
}
