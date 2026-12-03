package com.linktracker.scrapper.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record SourceChange(String kind, String itemId, String version, String title, String url, String beforeState, String afterState, Instant occurredAt) {
}
