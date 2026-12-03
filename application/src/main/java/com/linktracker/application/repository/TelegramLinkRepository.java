package com.linktracker.application.repository;

import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TelegramLinkRepository {
    private final JdbcTemplate jdbc;

    public boolean lockUnlinkedActiveUser(long userId) {
        return !jdbc.queryForList("SELECT id FROM users WHERE id=? AND status='ACTIVE' AND telegram_chat_id IS NULL FOR UPDATE",
                Long.class, userId).isEmpty();
    }

    public Instant replaceCode(long userId, String codeHash) {
        return jdbc.queryForObject("""
                INSERT INTO telegram_link_codes(user_id,code_hash,expires_at)
                VALUES (?, ?, clock_timestamp() + interval '10 minutes')
                ON CONFLICT (user_id) DO UPDATE SET code_hash=EXCLUDED.code_hash, expires_at=EXCLUDED.expires_at
                RETURNING expires_at
                """, (row, number) -> row.getTimestamp(1).toInstant(), userId, codeHash);
    }

    public Optional<Long> findValidCodeOwner(String codeHash) {
        return jdbc.queryForList("SELECT user_id FROM telegram_link_codes WHERE code_hash=? AND expires_at>clock_timestamp()",
                Long.class, codeHash).stream().findFirst();
    }

    public boolean deleteValidCode(long userId, String codeHash) {
        return jdbc.update("DELETE FROM telegram_link_codes WHERE user_id=? AND code_hash=? AND expires_at>clock_timestamp()",
                userId, codeHash) == 1;
    }

    public boolean bindChat(long userId, long chatId) {
        return jdbc.update("UPDATE users SET telegram_chat_id=?, telegram_verified_at=clock_timestamp() WHERE id=?",
                chatId, userId) == 1;
    }
}
