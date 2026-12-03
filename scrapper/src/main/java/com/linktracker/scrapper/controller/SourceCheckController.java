package com.linktracker.scrapper.controller;

import com.linktracker.scrapper.exception.InternalApiException;
import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.service.SourceCheckService;
import com.linktracker.scrapper.dto.monitoring.CheckReceipt;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class SourceCheckController {
    private final SourceCheckService checks;
    public SourceCheckController(SourceCheckService checks) { this.checks = checks; }
    @PostMapping("/internal/monitored-sources/{id}/check")
    public CheckReceipt check(@PathVariable long id) { return checks.check(id); }
    @ExceptionHandler(ProviderException.class)
    ResponseEntity<Map<String,String>> providerError(ProviderException exception) {
        var response = ResponseEntity.status(exception.status());
        if (exception.retryAfter() > 0) response.header("Retry-After", Long.toString(exception.retryAfter()));
        return response.body(Map.of("code", exception.code()));
    }
    @ExceptionHandler(InternalApiException.class)
    ResponseEntity<Map<String,String>> internalError(InternalApiException exception) {
        return ResponseEntity.status(exception.status()).body(Map.of("code", exception.getMessage()));
    }
}
