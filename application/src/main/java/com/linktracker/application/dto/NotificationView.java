package com.linktracker.application.dto;

import java.time.Instant;

public record NotificationView(long id, String kind, String title, String url, long sourceId, String sourceType,
                                   Instant createdAt, String telegramStatus) {}
