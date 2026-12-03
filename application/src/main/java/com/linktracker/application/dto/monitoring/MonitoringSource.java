package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record MonitoringSource(long sourceId, String type, String canonicalUrl, String externalId, long revision, SourceSnapshot snapshot) {
}
