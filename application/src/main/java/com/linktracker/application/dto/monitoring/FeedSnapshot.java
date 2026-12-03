package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record FeedSnapshot(String cursor, Map<String, ObservedItem> items) {

    public FeedSnapshot {
        if (cursor == null || items == null || items.size() > 1000) throw new IllegalArgumentException("Invalid feed snapshot");
        items = Collections.unmodifiableMap(new TreeMap<>(items));
    }
}
