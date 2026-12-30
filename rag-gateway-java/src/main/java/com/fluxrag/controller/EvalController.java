package com.fluxrag.controller;

import com.fluxrag.client.PythonEngineClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class EvalController {

    private final PythonEngineClient pythonEngineClient;

    public EvalController(PythonEngineClient pythonEngineClient) {
        this.pythonEngineClient = pythonEngineClient;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("service", "rag-gateway-java");
        try {
            Map<String, Object> pyHealth = pythonEngineClient.health();
            result.put("pythonEngine", pyHealth);
        } catch (Exception exc) {
            result.put("pythonEngine", Map.of("status", "DOWN", "error", exc.getMessage()));
        }
        return result;
    }

    @PostMapping("/eval/run")
    public Map<String, Object> runEval() {
        return pythonEngineClient.runEval();
    }
}
