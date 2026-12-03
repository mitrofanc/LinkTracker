package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record CheckSubmission(UUID checkId, long sourceId, long expectedRevision, SourceSnapshot snapshot, List<SourceChange> changes) {

    public CheckSubmission {
        if (checkId == null || sourceId < 1 || expectedRevision < 0 || snapshot == null || changes == null || changes.size() > 5000) throw new IllegalArgumentException("Invalid check submission");
        changes = List.copyOf(changes);
    }
}
