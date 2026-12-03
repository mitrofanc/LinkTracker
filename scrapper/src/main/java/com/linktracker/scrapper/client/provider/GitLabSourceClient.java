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
public class GitLabSourceClient implements SourceClient {
    private final ProviderTransport http;
    private final int maxPages;
    public GitLabSourceClient(ObjectMapper json,
            @Value("${providers.gitlab.base-url:https://gitlab.com/api/v4}") String base,
            @Value("${providers.gitlab.token:}") String token,
            @Value("${providers.max-pages:10}") int maxPages) {
        http = new ProviderTransport(base, "gitlab.com", Map.of("PRIVATE-TOKEN", token), json);
        this.maxPages = maxPages;
    }
    @Override public boolean supports(String type) { return "GITLAB".equals(type); }
    @Override public SourceSnapshot fetch(MonitoringSource source) {
        if (!source.externalId().matches("[a-zA-Z0-9_-][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*)+")
                || java.util.Arrays.asList(source.externalId().split("/")).contains("-")) throw ProviderException.invalidResponse();
        String path = "/projects/" + encoded(source.externalId());
        var project = http.get(path);
        if (!"public".equals(optional(project, "/visibility"))) {
            throw new ProviderException("SOURCE_NOT_PUBLIC", 403, 0);
        }
        for (String feature : new String[]{"repository_access_level", "issues_access_level", "merge_requests_access_level",
                "releases_access_level"}) {
            if ("private".equals(project.path(feature).asText())) {
                throw new ProviderException("SOURCE_FEATURE_NOT_PUBLIC", 403, 0);
            }
        }
        boolean emptyRepository = project.path("empty_repo").asBoolean(false);
        String branch = emptyRepository ? "" : text(project, "/default_branch");
        String web = "https://gitlab.com/" + source.externalId();
        var feeds = new TreeMap<String, FeedSnapshot>();
        if (emptyRepository && old(source, "COMMIT") != null && !old(source, "COMMIT").cursor().isEmpty()) {
            throw new ProviderException("PROVIDER_HISTORY_GAP", 502, 0);
        }
        feeds.put("COMMIT", emptyRepository ? new FeedSnapshot("", Map.of()) : FeedReader.read(old(source, "COMMIT"), false, maxPages,
                page -> http.get(path + "/repository/commits?ref_name=" + encoded(branch) + "&per_page=100&page=" + page),
                row -> text(row, "/id"), row -> {
                    String id = text(row, "/id"); Instant date = time(row, "/committed_date");
                    return item(id, text(row, "/title"), web + "/-/commit/" + id, "committed", date, date, id);
                }));
        for (String kind : new String[]{"ISSUE", "MERGE_REQUEST"}) {
            String endpoint = kind.equals("ISSUE") ? "/issues" : "/merge_requests";
            feeds.put(kind, FeedReader.read(old(source, kind), true, maxPages,
                    page -> http.get(path + endpoint + "?state=all&order_by=updated_at&sort=desc&per_page=100"
                            + (kind.equals("ISSUE") ? "&confidential=false" : "") + "&page=" + page),
                    row -> time(row, "/updated_at").toString(), row -> {
                        if (kind.equals("ISSUE") && row.path("confidential").asBoolean(false)) return null;
                        String id = text(row, "/iid"), state = text(row, "/state");
                        return item(id, text(row, "/title"), web + "/-" + endpoint + "/" + id, state,
                                time(row, "/created_at"), time(row, "/updated_at"), state,
                                text(row, "/title"), optional(row, "/description"), text(row, "/updated_at"));
                    }));
        }
        feeds.put("RELEASE", FeedReader.readAll(maxPages,
                page -> http.get(path + "/releases?order_by=released_at&sort=desc&per_page=100&page=" + page),
                row -> {
                    String tag = text(row, "/tag_name"); Instant date = time(row, "/released_at");
                    if (date.isAfter(Instant.now())) return null;
                    return item(tag, optional(row, "/name").isBlank() ? tag : text(row, "/name"),
                            web + "/-/releases/" + encoded(tag), "published", date, date, tag);
                }));
        return new SourceSnapshot(Instant.now(), feeds, topics(project.path("topics")));
    }
    private static FeedSnapshot old(MonitoringSource source, String feed) {
        return source.snapshot() == null ? null : source.snapshot().feeds().get(feed);
    }
}
