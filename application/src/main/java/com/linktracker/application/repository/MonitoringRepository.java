package com.linktracker.application.repository;

import com.linktracker.application.dto.monitoring.MonitoringSource;
import com.linktracker.application.dto.monitoring.SourceChange;
import com.linktracker.application.dto.monitoring.SourceSnapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
@RequiredArgsConstructor
public class MonitoringRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public List<MonitoringSource> findActiveSources(long afterId, int limit) {
        return jdbc.query("""
                SELECT s.id, s.type, s.canonical_url, s.external_id, COALESCE(m.revision,0) revision, NULL snapshot
                FROM sources s LEFT JOIN monitoring_states m ON m.source_id=s.id
                WHERE s.id > ? AND EXISTS (SELECT 1 FROM subscriptions sub JOIN users u ON u.id=sub.user_id
                    WHERE sub.source_id=s.id AND u.status='ACTIVE')
                ORDER BY s.id LIMIT ?
                """, this::mapSource, afterId, limit);
    }

    public Optional<MonitoringSource> findActiveSource(long id) {
        return jdbc.query("""
                SELECT s.id, s.type, s.canonical_url, s.external_id, COALESCE(m.revision,0) revision, m.snapshot
                FROM sources s LEFT JOIN monitoring_states m ON m.source_id=s.id
                WHERE s.id=? AND EXISTS (SELECT 1 FROM subscriptions sub JOIN users u ON u.id=sub.user_id
                    WHERE sub.source_id=s.id AND u.status='ACTIVE')
                """, this::mapSource, id).stream().findFirst();
    }

    public boolean lockSource(long sourceId) {
        return !jdbc.queryForList("SELECT id FROM sources WHERE id=? FOR UPDATE", Long.class, sourceId).isEmpty();
    }

    public Optional<StoredReceipt> findReceipt(UUID checkId) {
        return jdbc.query("""
                SELECT source_id,payload_hash,expected_revision,baseline,change_count
                FROM source_check_receipts WHERE check_id=?
                """, (row, number) -> new StoredReceipt(row.getLong("source_id"), row.getString("payload_hash"),
                row.getLong("expected_revision"), row.getBoolean("baseline"), row.getInt("change_count")),
                checkId).stream().findFirst();
    }

    public void insertReceipt(UUID checkId, long sourceId, long expectedRevision, String payloadHash,
            boolean baseline, int changeCount) {
        jdbc.update("""
                INSERT INTO source_check_receipts(check_id,source_id,expected_revision,payload_hash,baseline,change_count)
                VALUES (?,?,?,?,?,?)
                """, checkId, sourceId, expectedRevision, payloadHash, baseline, changeCount);
    }

    public void saveSnapshot(long sourceId, long revision, SourceSnapshot snapshot) {
        jdbc.update("""
                INSERT INTO monitoring_states(source_id,revision,snapshot) VALUES (?,?,CAST(? AS jsonb))
                ON CONFLICT(source_id) DO UPDATE SET revision=EXCLUDED.revision, snapshot=EXCLUDED.snapshot,
                    last_checked_at=CURRENT_TIMESTAMP
                """, sourceId, revision, json.writeValueAsString(snapshot));
    }

    public void replaceTopics(long sourceId, List<String> topics) {
        jdbc.update("DELETE FROM source_topics WHERE source_id=?", sourceId);
        for (String topic : topics.stream().distinct().toList()) {
            jdbc.update("INSERT INTO source_topics(source_id,topic) VALUES (?,?)", sourceId, topic);
        }
    }

    public void insertChange(UUID eventId, UUID checkId, long sourceId, SourceChange change) {
        jdbc.update("""
                INSERT INTO source_changes(event_id,check_id,source_id,kind,item_id,version,title,url,
                    before_state,after_state,occurred_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, eventId, checkId, sourceId, change.kind(), change.itemId(), change.version(),
                change.title(), change.url(), change.beforeState(), change.afterState(), Timestamp.from(change.occurredAt()));
    }

    public void createSubscriberNotifications(UUID checkId) {
        jdbc.update("""
                INSERT INTO notifications(event_id,user_id,telegram_status,delivery_chat_id)
                SELECT change.event_id, u.id,
                    CASE WHEN u.telegram_chat_id IS NULL THEN 'SKIPPED' ELSE 'PENDING' END,
                    u.telegram_chat_id
                FROM source_changes change JOIN subscriptions sub ON sub.source_id=change.source_id
                JOIN users u ON u.id=sub.user_id AND u.status='ACTIVE'
                WHERE change.check_id=?
                ON CONFLICT (event_id,user_id) DO NOTHING
                """, checkId);
    }

    private MonitoringSource mapSource(ResultSet row, int number) throws SQLException {
        return new MonitoringSource(row.getLong("id"), row.getString("type"), row.getString("canonical_url"),
                row.getString("external_id"), row.getLong("revision"), readSnapshot(row.getString("snapshot")));
    }

    private SourceSnapshot readSnapshot(String value) {
        return value == null ? null : json.readValue(value, SourceSnapshot.class);
    }

    public record StoredReceipt(long sourceId, String payloadHash, long expectedRevision, boolean baseline, int changeCount) {}
}
