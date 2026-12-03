package com.linktracker.application.dto.monitoring;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.*;

public record SourceSnapshot(Instant observedAt, Map<String, FeedSnapshot> feeds,
                             @JsonInclude(JsonInclude.Include.NON_NULL) List<String> topics) {

    public SourceSnapshot(Instant observedAt, Map<String, FeedSnapshot> feeds) {
        this(observedAt, feeds, null);
    }

    public SourceSnapshot {
        if (observedAt == null || feeds == null || feeds.isEmpty() || feeds.size() > 8) throw new IllegalArgumentException("Invalid source snapshot");
        feeds = Collections.unmodifiableMap(new TreeMap<>(feeds));
        topics = topics == null ? null : List.copyOf(topics);
    }
}
