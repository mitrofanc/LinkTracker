package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.dto.monitoring.*;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import static com.linktracker.scrapper.client.provider.ProviderData.*;

@Component
public class GitHubSourceClient implements SourceClient {
    private final ProviderTransport http;
    private final int maxPages;
    public GitHubSourceClient(ObjectMapper json,
            @Value("${providers.github.base-url:https://api.github.com}") String base,
            @Value("${providers.github.token:}") String token,
            @Value("${providers.max-pages:10}") int maxPages) {
        this.http = new ProviderTransport(base, "api.github.com", Map.of(
                "Authorization", token.isBlank() ? "" : "Bearer " + token,
                "X-GitHub-Api-Version", "2026-03-10"), json);
        this.maxPages = maxPages;
    }
    @Override public boolean supports(String type) { return "GITHUB".equals(type); }
    @Override public SourceSnapshot fetch(MonitoringSource source) {
        if (!source.externalId().matches("[a-z0-9]+(?:-[a-z0-9]+)*/[a-z0-9._-]+")
                || source.externalId().endsWith("/.") || source.externalId().endsWith("/..")) throw ProviderException.invalidResponse();
        String path = "/repos/" + source.externalId();
        var repository = http.get(path);
        if (repository.path("private").asBoolean(true) || "internal".equals(optional(repository, "/visibility"))) {
            throw new ProviderException("SOURCE_NOT_PUBLIC", 403, 0);
        }
        String defaultBranch = optional(repository, "/default_branch");
        String branch = defaultBranch.isBlank() ? "HEAD" : defaultBranch;
        String web = "https://github.com/" + source.externalId();
        var feeds = new TreeMap<String, FeedSnapshot>();
        feeds.put("COMMIT", FeedReader.read(old(source, "COMMIT"), false, maxPages,
                page -> http.get(path + "/commits?sha=" + encoded(branch) + "&per_page=100&page=" + page, true),
                row -> text(row, "/sha"), row -> {
                    String sha = text(row, "/sha");
                    Instant date = time(row, "/commit/committer/date");
                    return item(sha, text(row, "/commit/message"), web + "/commit/" + sha,
                            "committed", date, date, sha);
                }));
        feeds.put("ISSUE", FeedReader.read(old(source, "ISSUE"), true, maxPages,
                page -> http.get(path + "/issues?state=all&sort=updated&direction=desc&per_page=100&page=" + page),
                row -> time(row, "/updated_at").toString(), row -> {
                    if (row.has("pull_request")) return null;
                    String id = text(row, "/number"), state = text(row, "/state");
                    return item(id, text(row, "/title"), web + "/issues/" + id, state,
                            time(row, "/created_at"), time(row, "/updated_at"), state,
                            text(row, "/title"), optional(row, "/body"), text(row, "/updated_at"));
                }));
        feeds.put("PULL_REQUEST", FeedReader.read(old(source, "PULL_REQUEST"), true, maxPages,
                page -> http.get(path + "/pulls?state=all&sort=updated&direction=desc&per_page=100&page=" + page),
                row -> time(row, "/updated_at").toString(), row -> {
                    String id = text(row, "/number");
                    String state = optional(row, "/merged_at").isEmpty() ? text(row, "/state") : "merged";
                    return item(id, text(row, "/title"), web + "/pull/" + id, state,
                            time(row, "/created_at"), time(row, "/updated_at"), state,
                            text(row, "/title"), optional(row, "/body"), text(row, "/updated_at"));
                }));
        feeds.put("RELEASE", FeedReader.readAll(maxPages,
                page -> http.get(path + "/releases?per_page=100&page=" + page),
                row -> {
                    if (row.path("draft").asBoolean(false)) return null;
                    String id = text(row, "/id"), tag = text(row, "/tag_name");
                    Instant date = time(row, "/published_at");
                    return item(id, tag, web + "/releases/tag/" + encoded(tag), "published", date, date, id);
                }));
        return new SourceSnapshot(Instant.now(), feeds, topics(repository.path("topics")));
    }
    private static FeedSnapshot old(MonitoringSource source, String feed) {
        return source.snapshot() == null ? null : source.snapshot().feeds().get(feed);
    }
}
