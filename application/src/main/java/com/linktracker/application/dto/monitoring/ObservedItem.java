package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record ObservedItem(String id, String version, String title, String url, String state, Instant createdAt, Instant updatedAt) {
}
