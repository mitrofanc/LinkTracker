package com.linktracker.application.repository;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TelegramDeliveryRepository {
    private final JdbcTemplate jdbc;

    public void markExpiredClaimsUncertain() {
        jdbc.update("""
                UPDATE notifications SET telegram_status='UNCERTAIN'
                WHERE telegram_status='SENDING' AND next_attempt_at<=clock_timestamp()
                """);
    }

    public Optional<Delivery> claimNext() {
        return jdbc.query("""
                WITH claimed AS (
                    UPDATE notifications SET telegram_status='SENDING', attempts=attempts+1,
                        next_attempt_at=clock_timestamp() + interval '30 seconds'
                    WHERE id=(
                        SELECT n.id FROM notifications n WHERE n.telegram_status='PENDING'
                        AND n.next_attempt_at<=clock_timestamp()
                        ORDER BY n.next_attempt_at,n.id LIMIT 1 FOR UPDATE SKIP LOCKED
                    )
                    RETURNING id,event_id,user_id,delivery_chat_id,attempts
                )
                SELECT claimed.*,c.kind,c.title,c.url,COALESCE(u.status='ACTIVE'
                       AND u.telegram_chat_id=claimed.delivery_chat_id,false) AS eligible
                FROM claimed JOIN users u ON u.id=claimed.user_id
                JOIN source_changes c ON c.event_id=claimed.event_id
                """, (row, number) -> new Delivery(row.getLong("id"), row.getLong("delivery_chat_id"),
                row.getInt("attempts"), row.getBoolean("eligible"),
                row.getString("kind"), row.getString("title"), row.getString("url"))).stream().findFirst();
    }

    public void finish(long id, int attempts, String status, long delay) {
        jdbc.update("""
                UPDATE notifications SET telegram_status=?,
                    next_attempt_at=clock_timestamp() + (? * interval '1 second'),
                    delivered_at=CASE WHEN ?='SENT' THEN clock_timestamp() ELSE NULL END
                WHERE id=? AND attempts=? AND telegram_status='SENDING'
                """, status, delay, status, id, attempts);
    }

    public record Delivery(long id, long chatId, int attempts, boolean eligible, String kind, String title, String url) {}
}
