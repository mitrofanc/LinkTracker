package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.dto.monitoring.*;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class FeedReaderTests {
    private final JsonMapper json = JsonMapper.builder().build();
    @Test void fetchesMoreThanOnePageWithoutLosingNewItems() {
        var previous = new FeedSnapshot("old", Map.of());
        var first = json.createArrayNode();
        for (int i = 0; i < 100; i++) first.addObject().put("id", "new-" + i);
        var last = json.createArrayNode(); last.addObject().put("id", "old");
        var feed = FeedReader.read(previous, false, 2, page -> page == 1 ? first : last,
                row -> row.path("id").asText(), row -> new ObservedItem(row.path("id").asText(), "v", "title", "url", "state", Instant.EPOCH, Instant.EPOCH));
        assertThat(feed.items()).hasSize(100); assertThat(feed.cursor()).isEqualTo("new-0");
    }
    @Test void pageLimitAndLostHistoryAreExplicitFailures() {
        var first = json.createArrayNode(); for (int i = 0; i < 100; i++) first.addObject().put("id", "new-" + i);
        assertThatThrownBy(() -> FeedReader.read(new FeedSnapshot("old", Map.of()), false, 1,
                page -> first, row -> row.path("id").asText(), row -> null))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.code()).isEqualTo("PROVIDER_PAGE_LIMIT"));
        assertThatThrownBy(() -> FeedReader.read(new FeedSnapshot("gone", Map.of()), false, 1,
                page -> json.createArrayNode(), row -> "", row -> null))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.code()).isEqualTo("PROVIDER_HISTORY_GAP"));
    }
    @Test void unpublishedItemsNeverBecomeTheIdCursor() {
        var rows = json.readTree("[{\"id\":\"draft\"},{\"id\":\"published\"}]");
        var feed = FeedReader.read(null, false, 1, page -> rows, row -> row.path("id").asText(),
                row -> row.path("id").asText().equals("draft") ? null : new ObservedItem("published", "v", "title", "url", "state", Instant.EPOCH, Instant.EPOCH));
        assertThat(feed.cursor()).isEqualTo("published");
        assertThat(feed.items()).containsOnlyKeys("published");
    }
    @Test void releaseScanIncludesNewPublicationBelowAnAlreadyKnownRelease() {
        var rows = json.readTree("[{\"id\":\"known\"},{\"id\":\"old-draft-now-published\"}]");
        var feed = FeedReader.readAll(1, page -> rows,
                row -> new ObservedItem(row.path("id").asText(), "v", "title", "url", "published", Instant.EPOCH, Instant.EPOCH));
        assertThat(feed.items()).containsKeys("known", "old-draft-now-published");
    }
    @Test void boundedHistoryNeverEvictsAnUnreportedOldDatedCommit() {
        var history = new java.util.TreeMap<String, ObservedItem>();
        for (int i = 0; i < 1000; i++) history.put("prior-" + i, new ObservedItem("prior-" + i, "v", "title", "url", "state", Instant.now(), Instant.now()));
        var rows = json.readTree("[{\"id\":\"new-with-old-date\"},{\"id\":\"head\"}]");
        var feed = FeedReader.read(new FeedSnapshot("head", history), false, 1,
                page -> rows, row -> row.path("id").asText(),
                row -> new ObservedItem(row.path("id").asText(), "v", "title", "url", "state", Instant.EPOCH, Instant.EPOCH));
        assertThat(feed.items()).hasSize(1000).containsKey("new-with-old-date");
    }
    @Test void unchangedTimeCursorDoesNotMoveBackwardsAtEqualTimestamp() {
        String cursor = "2026-11-12T10:00:00Z";
        var rows = json.readTree("[{\"time\":\"2026-11-12T10:00:00Z\"},{\"time\":\"2026-11-12T09:00:00Z\"}]");
        var feed = FeedReader.read(new FeedSnapshot(cursor, Map.of()), true, 1,
                page -> rows, row -> row.path("time").asText(), row -> null);
        assertThat(feed.cursor()).isEqualTo(cursor);
    }
}
