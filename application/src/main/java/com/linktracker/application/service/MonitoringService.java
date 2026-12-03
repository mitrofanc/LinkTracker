package com.linktracker.application.service;

import com.linktracker.application.dto.monitoring.*;
import com.linktracker.application.exception.InternalApiException;
import com.linktracker.application.repository.MonitoringRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class MonitoringService {
    private final MonitoringRepository repository;
    private final ObjectMapper json;
    public MonitoringService(MonitoringRepository repository, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<MonitoringSource> sources(long afterId, int limit) {
        if (afterId < 0 || limit < 1 || limit > 100) throw new InternalApiException(400, "INVALID_PAGE");
        return repository.findActiveSources(afterId, limit);
    }

    @Transactional(readOnly = true)
    public MonitoringSource source(long id) {
        if (id < 1) throw new InternalApiException(400, "INVALID_SOURCE_ID");
        return repository.findActiveSource(id)
                .orElseThrow(() -> new InternalApiException(404, "SOURCE_NOT_ACTIVE"));
    }

    @Transactional
    public CheckReceipt accept(CheckSubmission request) {
        // Lock the catalog row even for the first check, when monitoring_states does not exist yet.
        if (!repository.lockSource(request.sourceId())) throw new InternalApiException(404, "SOURCE_NOT_FOUND");
        String payloadHash = hash(json.writeValueAsString(request));
        var existing = repository.findReceipt(request.checkId());
        if (existing.isPresent()) {
            var receipt = existing.get();
            if (receipt.sourceId() != request.sourceId() || !receipt.payloadHash().equals(payloadHash)) {
                throw new InternalApiException(409, "CHECK_ID_REUSED");
            }
            return new CheckReceipt(request.checkId(), request.sourceId(), receipt.expectedRevision() + 1,
                    receipt.baseline(), receipt.changeCount());
        }
        MonitoringSource current = source(request.sourceId());
        if (current.revision() != request.expectedRevision()) throw new InternalApiException(409, "STALE_REVISION");
        boolean baseline = current.snapshot() == null;
        if (baseline && !request.changes().isEmpty()) throw new InternalApiException(400, "BASELINE_MUST_NOT_NOTIFY");
        validateSnapshot(current.type(), request.snapshot());
        for (SourceChange change : request.changes()) validateChange(current, change, request.snapshot());
        long revision = current.revision() + 1;
        repository.insertReceipt(request.checkId(), request.sourceId(), request.expectedRevision(),
                payloadHash, baseline, request.changes().size());
        repository.saveSnapshot(request.sourceId(), revision, request.snapshot());
        if (request.snapshot().topics() != null) {
            repository.replaceTopics(request.sourceId(), request.snapshot().topics());
        }
        int index = 0;
        for (SourceChange change : request.changes()) {
            UUID eventId = UUID.nameUUIDFromBytes((request.checkId() + ":" + index++).getBytes(StandardCharsets.UTF_8));
            repository.insertChange(eventId, request.checkId(), request.sourceId(), change);
        }
        if (!request.changes().isEmpty()) repository.createSubscriberNotifications(request.checkId());
        return new CheckReceipt(request.checkId(), request.sourceId(), revision, baseline, request.changes().size());
    }

    private void validateSnapshot(String type, SourceSnapshot snapshot) {
        Set<String> expected = switch (type) {
            case "GITHUB" -> Set.of("COMMIT", "ISSUE", "PULL_REQUEST", "RELEASE");
            case "GITLAB" -> Set.of("COMMIT", "ISSUE", "MERGE_REQUEST", "RELEASE");
            case "STACK_OVERFLOW" -> Set.of("QUESTION", "ANSWER", "COMMENT");
            default -> throw new InternalApiException(400, "UNSUPPORTED_SOURCE_TYPE");
        };
        if (!snapshot.feeds().keySet().equals(expected)) throw new InternalApiException(400, "INCOMPLETE_SNAPSHOT");
        if (snapshot.topics() != null && (snapshot.topics().size() > 32
                || snapshot.topics().stream().anyMatch(topic -> !topic.matches("[a-z0-9][a-z0-9._+#-]{0,63}")))) {
            throw new InternalApiException(400, "INVALID_SOURCE_TOPICS");
        }
        if (snapshot.observedAt().isAfter(Instant.now().plusSeconds(30))) throw new InternalApiException(400, "INVALID_OBSERVATION_TIME");
        for (var feed : snapshot.feeds().values()) for (var entry : feed.items().entrySet()) {
            var item = entry.getValue();
            if (item == null || !entry.getKey().equals(item.id()) || item.version() == null
                    || !item.version().matches("[0-9a-f]{64}") || item.title() == null || item.title().length() > 300
                    || item.createdAt() == null || item.updatedAt() == null || item.state() == null || item.url() == null) {
                throw new InternalApiException(400, "INVALID_SNAPSHOT_ITEM");
            }
        }
    }

    private void validateChange(MonitoringSource source, SourceChange change, SourceSnapshot snapshot) {
        if (change == null || change.kind() == null || !change.kind().matches("[A-Z_]{1,64}")
                || change.itemId() == null || change.version() == null || change.title() == null
                || change.title().length() > 300 || change.url() == null || change.afterState() == null
                || change.occurredAt() == null) throw new InternalApiException(400, "INVALID_CHANGE");
        boolean found = snapshot.feeds().values().stream().flatMap(feed -> feed.items().values().stream())
                .anyMatch(item -> item.id().equals(change.itemId()) && item.version().equals(change.version())
                        && item.url().equals(change.url()) && item.state().equals(change.afterState()));
        if (!found) throw new InternalApiException(400, "CHANGE_WITHOUT_OBSERVATION");
        java.net.URI url;
        try { url = java.net.URI.create(change.url()); }
        catch (RuntimeException exception) { throw new InternalApiException(400, "INVALID_CHANGE_URL"); }
        String host = switch(source.type()) { case "GITHUB" -> "github.com"; case "GITLAB" -> "gitlab.com"; default -> "stackoverflow.com"; };
        if (!"https".equals(url.getScheme()) || !host.equals(url.getHost()) || url.getUserInfo() != null || url.getPort() != -1) {
            throw new InternalApiException(400, "INVALID_CHANGE_URL");
        }
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
