package com.linktracker.application.repository;

import com.linktracker.application.dto.SourceResponse;
import com.linktracker.application.dto.NotificationView;
import com.linktracker.application.dto.Recommendation;
import com.linktracker.application.model.SourceType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class WorkspaceReadRepository {
    private final JdbcTemplate jdbc;

    public List<NotificationView> findNotifications(long userId, long before, int limit) {
        return jdbc.query("""
                SELECT n.id,c.kind,c.title,c.url,c.source_id,s.type,n.created_at,n.telegram_status
                FROM notifications n JOIN source_changes c ON c.event_id=n.event_id
                JOIN sources s ON s.id=c.source_id
                WHERE n.user_id=? AND n.id<? ORDER BY n.id DESC LIMIT ?
                """, (row, number) -> new NotificationView(row.getLong("id"), row.getString("kind"),
                        row.getString("title"), row.getString("url"), row.getLong("source_id"), row.getString("type"),
                        row.getTimestamp("created_at").toInstant(), row.getString("telegram_status")), userId, before, limit);
    }

    public List<Recommendation> findRecommendations(long userId) {
        return jdbc.query("""
                WITH profile AS (
                    SELECT DISTINCT t.tag
                    FROM subscriptions sub JOIN subscription_tags t ON t.subscription_id=sub.id
                    WHERE sub.user_id=?
                ), peer_tags AS (
                    SELECT DISTINCT sub.user_id, t.tag
                    FROM profile JOIN subscription_tags t USING (tag)
                    JOIN subscriptions sub ON sub.id=t.subscription_id
                    JOIN users u ON u.id=sub.user_id AND u.status='ACTIVE'
                    WHERE sub.user_id<>?
                ), candidate_matches AS (
                    SELECT DISTINCT sub.source_id, peer.tag
                    FROM peer_tags peer JOIN subscriptions sub ON sub.user_id=peer.user_id
                    WHERE NOT EXISTS (SELECT 1 FROM subscriptions own WHERE own.user_id=? AND own.source_id=sub.source_id)
                )
                SELECT s.id,s.type,s.canonical_url,s.external_id,count(*) AS score,
                    array_agg(matches.tag ORDER BY matches.tag) AS matches
                FROM candidate_matches matches JOIN sources s ON s.id=matches.source_id
                GROUP BY s.id ORDER BY score DESC,s.id LIMIT 20
                """, (row, number) -> new Recommendation(source(row), row.getInt("score"),
                        List.of((String[]) row.getArray("matches").getArray())), userId, userId, userId);
    }

    private static SourceResponse source(ResultSet row) throws SQLException {
        return new SourceResponse(row.getLong("id"), SourceType.valueOf(row.getString("type")),
                row.getString("canonical_url"), row.getString("external_id"));
    }
}
