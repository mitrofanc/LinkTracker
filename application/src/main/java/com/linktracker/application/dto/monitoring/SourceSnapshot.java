package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record SourceSnapshot(Instant observedAt, Map<String, FeedSnapshot> feeds) {

    public SourceSnapshot {
        if (observedAt == null || feeds == null || feeds.isEmpty() || feeds.size() > 8) throw new IllegalArgumentException("Invalid source snapshot");
        feeds = Collections.unmodifiableMap(new TreeMap<>(feeds));
    }
}
