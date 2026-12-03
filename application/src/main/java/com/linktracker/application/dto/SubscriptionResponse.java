package com.linktracker.application.dto;

import java.time.Instant;
import java.util.List;

public record SubscriptionResponse(Long id, SourceResponse source, Instant createdAt, List<String> tags) {
}
