package com.linktracker.scrapper.service;

import com.linktracker.scrapper.client.InternalHttpClient;
import com.linktracker.scrapper.exception.InternalApiException;
import com.linktracker.scrapper.dto.monitoring.*;
import com.linktracker.scrapper.client.provider.SourceClient;
import com.linktracker.scrapper.client.provider.ProviderData;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class SourceCheckService {
    private final InternalHttpClient application;
    private final List<SourceClient> clients;
    private final SourceChangeDetector detector;
    private final ObjectMapper json;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    public SourceCheckService(List<SourceClient> clients, SourceChangeDetector detector, ObjectMapper json,
            @Value("${internal.application-url:http://127.0.0.1:8080}") String base,
            @Value("${internal.api.token:}") String token) {
        this.clients = clients; this.detector = detector; this.json = json;
        application = new InternalHttpClient(base, token, json);
    }
    public CheckReceipt check(long sourceId) {
        if (sourceId < 1) throw new InternalApiException(400, "INVALID_SOURCE_ID");
        if (!running.add(sourceId)) throw new InternalApiException(409, "CHECK_ALREADY_RUNNING");
        try {
            return checkSource(sourceId);
        } finally {
            running.remove(sourceId);
        }
    }

    public MonitoringSource[] catalog(long afterId, int limit) {
        return application.request(HttpMethod.GET, "/internal/monitoring-sources?afterId=" + afterId + "&limit=" + limit,
                null, MonitoringSource[].class);
    }

    private CheckReceipt checkSource(long sourceId) {
        MonitoringSource source = application.request(HttpMethod.GET, "/internal/monitoring-sources/" + sourceId,
                null, MonitoringSource.class);
        SourceClient client = clients.stream().filter(candidate -> candidate.supports(source.type())).findFirst()
                .orElseThrow(() -> new InternalApiException(400, "UNSUPPORTED_SOURCE_TYPE"));
        SourceSnapshot snapshot = client.fetch(source);
        var changes = detector.compare(source.snapshot(), snapshot);
        String fingerprint = ProviderData.digest(json.writeValueAsString(snapshot));
        UUID checkId = UUID.nameUUIDFromBytes((sourceId + ":" + source.revision() + ":" + fingerprint).getBytes(StandardCharsets.UTF_8));
        var result = new CheckSubmission(checkId, sourceId, source.revision(), snapshot, changes);
        // If the response was lost after Application committed, replay the exact same request.
        try { return deliver(result); }
        catch (InternalApiException exception) {
            if (exception.status() != 503) throw exception;
            return deliver(result);
        }
    }
    private CheckReceipt deliver(CheckSubmission result) {
        return application.request(HttpMethod.POST, "/internal/source-checks", result, CheckReceipt.class);
    }
}
