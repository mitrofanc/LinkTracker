package com.linktracker.application.service;

import com.linktracker.application.client.TelegramClient;
import com.linktracker.application.exception.ProductException;
import com.linktracker.application.model.UserStatus;
import com.linktracker.application.repository.TelegramLinkRepository;
import com.linktracker.application.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TelegramLinkService {
    private final TelegramLinkRepository repository;
    private final TelegramClient telegram;
    private final WorkspaceQueryService workspace;
    private final UserRepository users;
    private final SecureRandom random = new SecureRandom();

    public Status status(long userId) {
        var binding = users.findProjectedByIdAndStatus(userId, UserStatus.ACTIVE)
                .orElseThrow(() -> new BadCredentialsException("Account is unavailable"));
        return new Status(telegram.enabled(), binding.getTelegramChatId() != null);
    }

    @Transactional
    public Link issue(long userId) {
        workspace.requireActive(userId);
        if (!telegram.enabled()) throw new ProductException(HttpStatus.SERVICE_UNAVAILABLE, "TELEGRAM_DISABLED");
        if (!repository.lockUnlinkedActiveUser(userId)) {
            throw new ProductException(HttpStatus.CONFLICT, "TELEGRAM_ALREADY_LINKED");
        }
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expiry = repository.replaceCode(userId, hash(code));
        return new Link(telegram.link(code), expiry);
    }

    @Transactional
    public boolean consume(String code, long chatId) {
        if (!code.matches("[A-Za-z0-9_-]{32}") || chatId <= 0) return false;
        String hash = hash(code);
        var owner = repository.findValidCodeOwner(hash);
        if (owner.isEmpty()) return false;
        long userId = owner.get();
        if (!repository.lockUnlinkedActiveUser(userId) || !repository.deleteValidCode(userId, hash)) return false;
        return repository.bindChat(userId, chatId);
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public record Status(boolean enabled, boolean linked) {}
    public record Link(String url, Instant expiresAt) {}
}
