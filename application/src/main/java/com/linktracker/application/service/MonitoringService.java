package com.linktracker.application.service;

import com.linktracker.application.exception.InternalApiException;
import com.linktracker.application.dto.monitoring.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class MonitoringService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public MonitoringService(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    @Transactional(readOnly = true)
    public List<MonitoringSource> sources(long afterId, int limit) {
        if (afterId < 0 || limit < 1 || limit > 100) throw new InternalApiException(400, "INVALID_PAGE");
        return jdbc.query("""
                SELECT s.id, s.type, s.canonical_url, s.external_id, COALESCE(m.revision,0) revision, NULL snapshot
                FROM sources s LEFT JOIN monitoring_states m ON m.source_id=s.id
                WHERE s.id > ? AND EXISTS (SELECT 1 FROM subscriptions sub JOIN users u ON u.id=sub.user_id
                    WHERE sub.source_id=s.id AND u.status='ACTIVE')
                ORDER BY s.id LIMIT ?
                """, (r, n) -> new MonitoringSource(r.getLong("id"), r.getString("type"),
                        r.getString("canonical_url"), r.getString("external_id"), r.getLong("revision"),
                        readSnapshot(r.getString("snapshot"))), afterId, limit);
    }

    @Transactional(readOnly = true)
    public MonitoringSource source(long id) {
        if (id < 1) throw new InternalApiException(400, "INVALID_SOURCE_ID");
        return jdbc.query("""
                SELECT s.id, s.type, s.canonical_url, s.external_id, COALESCE(m.revision,0) revision, m.snapshot
                FROM sources s LEFT JOIN monitoring_states m ON m.source_id=s.id
                WHERE s.id=? AND EXISTS (SELECT 1 FROM subscriptions sub JOIN users u ON u.id=sub.user_id
                    WHERE sub.source_id=s.id AND u.status='ACTIVE')
                """, (r, n) -> new MonitoringSource(r.getLong("id"), r.getString("type"),
                        r.getString("canonical_url"), r.getString("external_id"), r.getLong("revision"),
                        readSnapshot(r.getString("snapshot"))), id).stream().findFirst()
                .orElseThrow(() -> new InternalApiException(404, "SOURCE_NOT_ACTIVE"));
    }

    @Transactional
    public CheckReceipt accept(CheckSubmission request) {
        // Lock the catalog row even for the first check, when monitoring_states does not exist yet.
        var ids = jdbc.queryForList("SELECT id FROM sources WHERE id=? FOR UPDATE", Long.class, request.sourceId());
        if (ids.isEmpty()) throw new InternalApiException(404, "SOURCE_NOT_FOUND");
        String payloadHash = hash(json.writeValueAsString(request));
        var receipts = jdbc.query("SELECT * FROM source_check_receipts WHERE check_id=?", (r, n) -> {
            if (r.getLong("source_id") != request.sourceId() || !r.getString("payload_hash").equals(payloadHash)) {
                throw new InternalApiException(409, "CHECK_ID_REUSED");
            }
            return new CheckReceipt(request.checkId(), request.sourceId(), r.getLong("expected_revision") + 1,
                    r.getBoolean("baseline"), r.getInt("change_count"));
        }, request.checkId());
        if (!receipts.isEmpty()) return receipts.get(0);
        MonitoringSource current = source(request.sourceId());
        if (current.revision() != request.expectedRevision()) throw new InternalApiException(409, "STALE_REVISION");
        boolean baseline = current.snapshot() == null;
        if (baseline && !request.changes().isEmpty()) throw new InternalApiException(400, "BASELINE_MUST_NOT_NOTIFY");
        validateSnapshot(current.type(), request.snapshot());
        for (SourceChange change : request.changes()) validateChange(current, change, request.snapshot());
        long revision = current.revision() + 1;
        jdbc.update("""
                INSERT INTO source_check_receipts(check_id,source_id,expected_revision,payload_hash,baseline,change_count)
                VALUES (?,?,?,?,?,?)
                """, request.checkId(), request.sourceId(), request.expectedRevision(), payloadHash, baseline, request.changes().size());
        jdbc.update("""
                INSERT INTO monitoring_states(source_id,revision,snapshot) VALUES (?,?,CAST(? AS jsonb))
                ON CONFLICT(source_id) DO UPDATE SET revision=EXCLUDED.revision, snapshot=EXCLUDED.snapshot,
                    last_checked_at=CURRENT_TIMESTAMP
                """, request.sourceId(), revision, json.writeValueAsString(request.snapshot()));
        int index = 0;
        for (SourceChange change : request.changes()) {
            UUID eventId = UUID.nameUUIDFromBytes((request.checkId() + ":" + index++).getBytes(StandardCharsets.UTF_8));
            jdbc.update("""
                    INSERT INTO source_changes(event_id,check_id,source_id,kind,item_id,version,title,url,
                        before_state,after_state,occurred_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """, eventId, request.checkId(), request.sourceId(), change.kind(), change.itemId(), change.version(),
                    change.title(), change.url(), change.beforeState(), change.afterState(), java.sql.Timestamp.from(change.occurredAt()));
        }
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
    private SourceSnapshot readSnapshot(String value) { return value == null ? null : json.readValue(value, SourceSnapshot.class); }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
