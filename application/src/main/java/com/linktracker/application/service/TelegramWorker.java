package com.linktracker.application.service;

import com.linktracker.application.client.TelegramClient;
import com.linktracker.application.client.TelegramClient.TelegramFailure;
import com.linktracker.application.repository.TelegramDeliveryRepository;
import com.linktracker.application.repository.TelegramDeliveryRepository.Delivery;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class TelegramWorker {
    private static final Logger log = LoggerFactory.getLogger(TelegramWorker.class);
    private final TelegramClient telegram;
    private final TelegramLinkService links;
    private final TelegramDeliveryRepository deliveries;
    private long offset;
    private Instant pollAfter = Instant.EPOCH;
    private Instant lastUpdate = Instant.now();
    private Instant sendAfter = Instant.EPOCH;

    @Scheduled(fixedDelayString = "${telegram.poll-delay:1s}")
    public void poll() {
        if (!telegram.enabled() || Instant.now().isBefore(pollAfter)) return;
        if (Instant.now().isAfter(lastUpdate.plusSeconds(6 * 86400L))) offset = 0;
        try {
            JsonNode updates = telegram.updates(offset);
            for (JsonNode update : updates) {
                if (!update.path("update_id").isIntegralNumber()) continue;
                JsonNode message = update.path("message");
                JsonNode chat = message.path("chat");
                String command = message.path("text").asText("");
                if ("private".equals(chat.path("type").asText()) && chat.path("id").isIntegralNumber()
                        && command.startsWith("/start ") && command.length() == 39) {
                    try {
                        links.consume(command.substring(7), chat.path("id").asLong());
                    } catch (DuplicateKeyException exception) {
                        log.info("Telegram account already linked");
                    }
                }
                offset = Math.max(offset, update.path("update_id").asLong() + 1);
                lastUpdate = Instant.now();
            }
        } catch (TelegramFailure failure) {
            pollAfter = Instant.now().plusSeconds(Math.min(86400, Math.max(5, failure.retryAfter())));
            log.warn("Telegram polling failed (code {})", failure.code());
        }
    }

    @Scheduled(fixedDelayString = "${telegram.delivery-delay:1s}")
    public void deliver() {
        if (!telegram.enabled() || Instant.now().isBefore(sendAfter)) return;
        deliveries.markExpiredClaimsUncertain();
        for (int index = 0; index < 10; index++) {
            var job = deliveries.claimNext();
            if (job.isEmpty() || !send(job.get())) return;
        }
    }

    private boolean send(Delivery job) {
        if (!job.eligible()) {
            finish(job, "SKIPPED", 0);
            return true;
        }
        try {
            telegram.sendHtml(job.chatId(), NotificationLabels.telegramMessage(job.kind(), job.title(), job.url()));
            finish(job, "SENT", 0);
        } catch (TelegramFailure failure) {
            int code = failure.code();
            if (code == 429) {
                long delay = Math.min(86400, Math.max(1, failure.retryAfter()));
                sendAfter = Instant.now().plusSeconds(delay);
                finish(job, job.attempts() < 5 ? "PENDING" : "FAILED", delay);
                return false;
            }
            if (code >= 500) {
                finish(job, job.attempts() < 5 ? "PENDING" : "FAILED", 1L << job.attempts());
                return false;
            }
            finish(job, code == 0 ? "UNCERTAIN" : "FAILED", 0);
        }
        return true;
    }

    private void finish(Delivery job, String status, long delay) {
        deliveries.finish(job.id(), job.attempts(), status, delay);
    }
}
