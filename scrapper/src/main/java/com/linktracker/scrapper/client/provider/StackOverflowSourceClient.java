package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.dto.monitoring.*;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.linktracker.scrapper.client.provider.ProviderData.*;

@Component
public class StackOverflowSourceClient implements SourceClient {
    private final ProviderTransport http;
    private final String key;
    private final int maxPages;
    private final Map<String, Instant> backoff = new ConcurrentHashMap<>();
    private final Map<String, SourceSnapshot> cache = new ConcurrentHashMap<>();
    public StackOverflowSourceClient(ObjectMapper json,
            @Value("${providers.stackoverflow.base-url:https://api.stackexchange.com/2.3}") String base,
            @Value("${providers.stackoverflow.key:}") String key,
            @Value("${providers.max-pages:10}") int maxPages) {
        http = new ProviderTransport(base, "api.stackexchange.com", Map.of(), json);
        this.key = key; this.maxPages = maxPages;
    }
    @Override public boolean supports(String type) { return "STACK_OVERFLOW".equals(type); }
    @Override public synchronized SourceSnapshot fetch(MonitoringSource source) {
        if (!source.externalId().matches("[1-9][0-9]{0,18}")) throw ProviderException.invalidResponse();
        SourceSnapshot cached = cache.get(source.externalId());
        if (cached != null && cached.observedAt().plusSeconds(60).isAfter(Instant.now())) return cached;
        String path = "/questions/" + source.externalId();
        String web = "https://stackoverflow.com/questions/" + source.externalId();
        var wrapper = request(path, "question", 1, "activity");
        JsonNode questions = wrapper.path("items");
        if (questions.isEmpty()) throw new ProviderException("SOURCE_NOT_FOUND", 404, 0);
        if (questions.size() != 1) throw ProviderException.invalidResponse();
        var q = questions.get(0);
        if (!text(q, "/question_id").equals(source.externalId())) throw ProviderException.invalidResponse();
        String state = optional(q, "/closed_date").isEmpty() ? "open" : "closed";
        var question = item(source.externalId(), text(q, "/title"), web, state,
                time(q, "/creation_date"), time(q, "/last_activity_date"), state,
                text(q, "/title"), text(q, "/body"), optional(q, "/accepted_answer_id"),
                optional(q, "/last_edit_date"));
        var feeds = new TreeMap<String, FeedSnapshot>();
        feeds.put("QUESTION", new FeedSnapshot(question.updatedAt().toString(), Map.of(question.id(), question)));
        feeds.put("ANSWER", FeedReader.read(old(source, "ANSWER"), true, maxPages,
                pages(path + "/answers", "answers", "activity"),
                row -> time(row, "/last_activity_date").toString(), row -> {
                    String id = text(row, "/answer_id");
                    return item(id, "Answer #" + id, "https://stackoverflow.com/a/" + id,
                            row.path("is_accepted").asBoolean(false) ? "accepted" : "posted",
                            time(row, "/creation_date"), time(row, "/last_activity_date"),
                            text(row, "/body"), optional(row, "/last_edit_date"), optional(row, "/is_accepted"));
                }));
        feeds.put("COMMENT", FeedReader.read(old(source, "COMMENT"), true, maxPages,
                pages(path + "/comments", "comments", "creation"),
                row -> time(row, "/creation_date").toString(), row -> {
                    String id = text(row, "/comment_id"); Instant date = time(row, "/creation_date");
                    return item(id, text(row, "/body"), web + "#comment" + id + "_" + source.externalId(),
                            "posted", date, date, text(row, "/body"));
                }));
        SourceSnapshot snapshot = new SourceSnapshot(Instant.now(), feeds, topics(q.path("tags")));
        // Bound the local freshness cache; durable state lives in Application, not here.
        cache.entrySet().removeIf(entry -> entry.getValue().observedAt().plusSeconds(60).isBefore(Instant.now()));
        if (cache.size() >= 1000) throw new ProviderException("PROVIDER_CACHE_CAPACITY", 503, 60);
        cache.put(source.externalId(), snapshot);
        return snapshot;
    }
    private java.util.function.Function<Integer, JsonNode> pages(String path, String method, String sort) {
        boolean[] finished = {false};
        return page -> {
            if (finished[0]) return tools.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            JsonNode wrapper = request(path, method, page, sort);
            finished[0] = !wrapper.path("has_more").asBoolean();
            return wrapper.path("items");
        };
    }
    private JsonNode request(String path, String method, int page, String sort) {
        Instant until = backoff.getOrDefault(method, Instant.EPOCH);
        if (Instant.now().isBefore(until)) throw new ProviderException("PROVIDER_BACKOFF", 503,
                Math.max(1, java.time.Duration.between(Instant.now(), until).toSeconds()));
        var wrapper = http.get(path + "?site=stackoverflow&filter=withbody&pagesize=100&order=desc&sort="
                + sort + "&page=" + page + (key.isBlank() ? "" : "&key=" + encoded(key)));
        if (wrapper.has("error_id")) throw new ProviderException("STACKEXCHANGE_API_ERROR", 503, 60);
        if (!wrapper.path("items").isArray() || !wrapper.path("has_more").isBoolean()) throw ProviderException.invalidResponse();
        int wait = wrapper.path("backoff").asInt(0);
        if (wait > 0) backoff.put(method, Instant.now().plusSeconds(wait));
        if (wrapper.path("quota_remaining").asInt(1) == 0) {
            backoff.put(method, Instant.now().plusSeconds(60));
            throw new ProviderException("PROVIDER_QUOTA_EXHAUSTED", 503, 60);
        }
        if (wrapper.path("has_more").asBoolean() && wrapper.path("items").size() < 100) {
            throw ProviderException.invalidResponse();
        }
        return wrapper;
    }
    private static FeedSnapshot old(MonitoringSource source, String feed) {
        return source.snapshot() == null ? null : source.snapshot().feeds().get(feed);
    }
}
