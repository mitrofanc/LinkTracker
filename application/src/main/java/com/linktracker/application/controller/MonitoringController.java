package com.linktracker.application.controller;

import com.linktracker.application.client.InternalHttpClient;
import com.linktracker.application.exception.InternalApiException;
import com.linktracker.application.service.MonitoringService;
import com.linktracker.application.dto.monitoring.*;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/internal")
public class MonitoringController {
    private final MonitoringService monitoring;
    private final InternalHttpClient scrapper;
    public MonitoringController(MonitoringService monitoring, ObjectMapper json,
            @Value("${internal.scrapper-url:http://127.0.0.1:8081}") String base,
            @Value("${internal.api.token:}") String token) {
        this.monitoring = monitoring; scrapper = new InternalHttpClient(base, token, json);
    }
    @GetMapping("/monitoring-sources")
    public List<MonitoringSource> sources(@RequestParam(defaultValue="0") long afterId,
            @RequestParam(defaultValue="100") int limit) { return monitoring.sources(afterId, limit); }
    @GetMapping("/monitoring-sources/{id}")
    public MonitoringSource source(@PathVariable long id) { return monitoring.source(id); }
    @PostMapping("/source-checks")
    public CheckReceipt accept(@RequestBody CheckSubmission request) { return monitoring.accept(request); }
    @PostMapping("/monitoring-sources/{id}/check")
    public CheckReceipt check(@PathVariable long id) {
        monitoring.source(id);
        return scrapper.request(HttpMethod.POST, "/internal/monitored-sources/" + id + "/check", null, CheckReceipt.class);
    }
    @ExceptionHandler(InternalApiException.class)
    ResponseEntity<java.util.Map<String,String>> internalError(InternalApiException exception) {
        return ResponseEntity.status(exception.status()).body(java.util.Map.of("code", exception.getMessage()));
    }
}
