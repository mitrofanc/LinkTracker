package com.linktracker.application.dto.monitoring;

import java.time.Instant;
import java.util.*;

public record CheckReceipt(UUID checkId, long sourceId, long revision, boolean baseline, int changeCount) {
}
