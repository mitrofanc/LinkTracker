package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.dto.monitoring.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

public final class FeedReader {
    private FeedReader() { }
    // Release APIs need a full bounded scan: an old draft can be published below
    // the first page's previous ID, so a head-only cursor would miss it.
    public static FeedSnapshot readAll(int maxPages, Function<Integer, JsonNode> pages,
            Function<JsonNode, ObservedItem> mapper) {
        var items = new TreeMap<String, ObservedItem>();
        for (int page = 1; page <= maxPages; page++) {
            JsonNode rows = pages.apply(page);
            if (!rows.isArray()) throw ProviderException.invalidResponse();
            for (JsonNode row : rows) {
                ObservedItem item = mapper.apply(row);
                if (item != null) items.put(item.id(), item);
                if (items.size() > 1000) throw new ProviderException("PROVIDER_PAGE_LIMIT", 503, 60);
            }
            if (rows.size() < 100) return new FeedSnapshot("", items);
        }
        throw new ProviderException("PROVIDER_PAGE_LIMIT", 503, 60);
    }
    // First check seeds one recent page. Later checks page back to the saved watermark.
    // Hitting maxPages without that boundary is an error, never a silent truncated snapshot.
    public static FeedSnapshot read(FeedSnapshot previous, boolean timeCursor, int maxPages,
            Function<Integer, JsonNode> pages, Function<JsonNode, String> cursor,
            Function<JsonNode, ObservedItem> mapper) {
        var items = new TreeMap<String, ObservedItem>();
        var observed = new TreeMap<String, ObservedItem>();
        if (previous != null) items.putAll(previous.items());
        String old = previous == null ? "" : previous.cursor();
        String next = old;
        boolean complete = false;
        for (int page = 1; page <= maxPages; page++) {
            JsonNode rows = pages.apply(page);
            if (!rows.isArray()) throw ProviderException.invalidResponse();
            boolean boundary = false;
            boolean first = true;
            for (JsonNode row : rows) {
                String position = cursor.apply(row);
                if (!old.isEmpty()) {
                    boolean reached = timeCursor ? Instant.parse(position).isBefore(Instant.parse(old)) : position.equals(old);
                    if (reached) { boundary = true; break; }
                }
                ObservedItem item = mapper.apply(row);
                if (!timeCursor && item == null) continue;
                if (page == 1 && first && (!timeCursor || old.isEmpty()
                        || !Instant.parse(position).isBefore(Instant.parse(old)))) next = position;
                first = false;
                if (item != null) {
                    observed.merge(item.id(), item, (a, b) -> a.updatedAt().isAfter(b.updatedAt()) ? a : b);
                    items.put(item.id(), observed.get(item.id()));
                    if (observed.size() > 1000) throw new ProviderException("PROVIDER_PAGE_LIMIT", 503, 60);
                }
            }
            if (previous == null || boundary || rows.size() < 100) {
                if (previous != null && !timeCursor && !old.isEmpty() && !boundary) {
                    throw new ProviderException("PROVIDER_HISTORY_GAP", 502, 0);
                }
                complete = true; break;
            }
        }
        if (!complete) throw new ProviderException("PROVIDER_PAGE_LIMIT", 503, 60);
        // Keep every item observed in this check, even an old-dated newly pushed
        // commit. Evict only historical entries, never a not-yet-reported observation.
        var bounded = new TreeMap<String, ObservedItem>(observed);
        items.values().stream().filter(item -> !bounded.containsKey(item.id()))
                .sorted(Comparator.comparing(ObservedItem::updatedAt).reversed().thenComparing(ObservedItem::id))
                .limit(1000 - observed.size()).forEach(item -> bounded.put(item.id(), item));
        return new FeedSnapshot(next, bounded);
    }
}
