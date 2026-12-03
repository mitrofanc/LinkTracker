package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.service.SourceChangeDetector;
import com.linktracker.scrapper.dto.monitoring.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class ProviderClientsTests {
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private HttpServer server;
    private ExecutorService executor;
    private String base;
    private final AtomicInteger phase = new AtomicInteger();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Map<String,String>> credentials = new CopyOnWriteArrayList<>();
    private final SourceChangeDetector detector = new SourceChangeDetector();

    @BeforeEach void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor(); server.setExecutor(executor);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().toString());
            credentials.add(Map.of("github", Optional.ofNullable(exchange.getRequestHeaders().getFirst("Authorization")).orElse(""),
                    "gitlab", Optional.ofNullable(exchange.getRequestHeaders().getFirst("PRIVATE-TOKEN")).orElse("")));
            String path = exchange.getRequestURI().getRawPath();
            String body;
            int status = 200;
            if (path.startsWith("/status/")) {
                status = Integer.parseInt(path.substring("/status/".length())); body = "{}";
                if (status == 429) exchange.getResponseHeaders().add("Retry-After", "17");
                if (status == 302) exchange.getResponseHeaders().add("Location", base + "/redirect-target");
            } else if (phase.get() == 4 && path.startsWith("/repos/") && path.endsWith("/commits")) {
                status = 409; body = "{\"message\":\"Git Repository is empty.\"}";
            } else if (path.equals("/bad-json")) body = "not-json";
            else if (path.equals("/slow")) {
                try { Thread.sleep(5500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                body = "{}";
            } else body = fixture(path);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start(); base = "http://127.0.0.1:" + server.getAddress().getPort();
    }
    @AfterEach void stopStub() { server.stop(0); executor.shutdownNow(); }

    @Test void privateProjectsNeverFetchTheirFeedsEvenWithCredentials() {
        phase.set(5);
        var github = new GitHubSourceClient(json, base, "github-only", 10);
        var gitlab = new GitLabSourceClient(json, base, "gitlab-only", 10);
        assertThatThrownBy(() -> github.fetch(source("GITHUB", "owner/repo", null)))
                .isInstanceOfSatisfying(ProviderException.class, error -> assertThat(error.code()).isEqualTo("SOURCE_NOT_PUBLIC"));
        assertThatThrownBy(() -> gitlab.fetch(source("GITLAB", "group/sub/repo", null)))
                .isInstanceOfSatisfying(ProviderException.class, error -> assertThat(error.code()).isEqualTo("SOURCE_NOT_PUBLIC"));
        assertThat(requests).containsExactly("/repos/owner/repo", "/projects/group%2Fsub%2Frepo");
    }

    @Test void githubBaselineUnchangedAndFourTypedChanges() {
        var client = new GitHubSourceClient(json, base, "github-only", 10);
        var baseline = client.fetch(source("GITHUB", "owner/repo", null));
        assertThat(detector.compare(null, baseline)).isEmpty();
        assertThat(detector.compare(baseline, client.fetch(source("GITHUB", "owner/repo", baseline)))).isEmpty();
        phase.set(1);
        var updated = client.fetch(source("GITHUB", "owner/repo", baseline));
        assertThat(detector.compare(baseline, updated)).extracting(SourceChange::kind)
                .containsExactlyInAnyOrder("COMMIT_ADDED", "ISSUE_CLOSED", "PULL_REQUEST_MERGED", "RELEASE_PUBLISHED");
        assertThat(requests).anyMatch(path -> path.contains("sha=main%2Fbranch"));
        assertThat(credentials).allSatisfy(headers -> {
            assertThat(headers.get("github")).isEqualTo("Bearer github-only");
            assertThat(headers.get("gitlab")).isEmpty();
        });
    }

    @Test void gitlabNestedProjectAndFourTypedChanges() {
        var client = new GitLabSourceClient(json, base, "gitlab-only", 10);
        var baseline = client.fetch(source("GITLAB", "group/sub/repo", null));
        phase.set(1);
        var updated = client.fetch(source("GITLAB", "group/sub/repo", baseline));
        assertThat(detector.compare(baseline, updated)).extracting(SourceChange::kind)
                .containsExactlyInAnyOrder("COMMIT_ADDED", "ISSUE_CLOSED", "MERGE_REQUEST_MERGED", "RELEASE_PUBLISHED");
        assertThat(requests).allMatch(path -> path.startsWith("/projects/group%2Fsub%2Frepo"));
        assertThat(credentials).allSatisfy(headers -> {
            assertThat(headers.get("github")).isEmpty(); assertThat(headers.get("gitlab")).isEqualTo("gitlab-only");
        });
    }

    @Test void stackoverflowQuestionAnswerCommentAndFreshnessCache() {
        var client = new StackOverflowSourceClient(json, base, "stack-key", 10);
        var baseline = client.fetch(source("STACK_OVERFLOW", "42", null));
        int count = requests.size();
        assertThat(client.fetch(source("STACK_OVERFLOW", "42", baseline))).isEqualTo(baseline);
        assertThat(requests).hasSize(count);
        phase.set(1);
        // A new process uses persisted state, not the previous instance's freshness cache.
        var restarted = new StackOverflowSourceClient(json, base, "stack-key", 10);
        var updated = restarted.fetch(source("STACK_OVERFLOW", "42", baseline));
        assertThat(detector.compare(baseline, updated)).extracting(SourceChange::kind)
                .containsExactlyInAnyOrder("QUESTION_UPDATED", "ANSWER_ACCEPTED", "COMMENT_CREATED");
        assertThat(requests).allMatch(path -> path.contains("site=stackoverflow") && path.contains("key=stack-key"));
        assertThat(credentials).allSatisfy(headers -> {
            assertThat(headers.get("github")).isEmpty(); assertThat(headers.get("gitlab")).isEmpty();
        });
    }

    @ParameterizedTest
    @CsvSource({"404,SOURCE_NOT_FOUND,404", "401,PROVIDER_ACCESS_DENIED,502", "403,PROVIDER_ACCESS_DENIED,502",
        "429,PROVIDER_RATE_LIMITED,503", "503,PROVIDER_UNAVAILABLE,503", "302,UNEXPECTED_PROVIDER_STATUS,502"})
    void mapsProviderErrorsAndNeverFollowsRedirects(int response, String code, int status) {
        var http = new ProviderTransport(base, "api.github.com", Map.of("Authorization", "Bearer private"), json);
        assertThatThrownBy(() -> http.get("/status/" + response)).isInstanceOfSatisfying(ProviderException.class, e -> {
            assertThat(e.code()).isEqualTo(code); assertThat(e.status()).isEqualTo(status);
            if (response == 429) assertThat(e.retryAfter()).isEqualTo(17);
        });
        assertThat(requests).hasSize(1);
    }

    @Test void malformedPayloadDoesNotBecomeAnEmptySnapshot() {
        var client = new GitHubSourceClient(json, base + "/bad-json", "", 10);
        assertThatThrownBy(() -> client.fetch(source("GITHUB", "owner/repo", null))).isInstanceOf(ProviderException.class);
    }

    @Test void readTimeoutIsBounded() {
        var http = new ProviderTransport(base, "api.github.com", Map.of(), json);
        long started = System.nanoTime();
        assertThatThrownBy(() -> http.get("/slow")).isInstanceOf(ProviderException.class);
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started).toSeconds()).isLessThan(10);
    }

    @Test void quotaAndBackoffAreNotIgnored() {
        phase.set(2);
        var client = new StackOverflowSourceClient(json, base, "", 10);
        assertThatThrownBy(() -> client.fetch(source("STACK_OVERFLOW", "42", null)))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.code()).isEqualTo("PROVIDER_QUOTA_EXHAUSTED"));
        phase.set(3);
        var blocked = new StackOverflowSourceClient(json, base, "", 10);
        blocked.fetch(source("STACK_OVERFLOW", "42", null));
        int count = requests.size();
        assertThatThrownBy(() -> blocked.fetch(source("STACK_OVERFLOW", "43", null)))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.code()).isEqualTo("PROVIDER_BACKOFF"));
        assertThat(requests).hasSize(count);
    }

    @Test void emptyRepositoriesSeedWithoutHistoricalCommits() {
        phase.set(4);
        var github = new GitHubSourceClient(json, base, "", 10);
        var gitlab = new GitLabSourceClient(json, base, "", 10);
        var gh = github.fetch(source("GITHUB", "owner/repo", null));
        var gl = gitlab.fetch(source("GITLAB", "group/sub/repo", null));
        assertThat(gh.feeds().get("COMMIT").items()).isEmpty();
        assertThat(gl.feeds().get("COMMIT").items()).isEmpty();
        phase.set(0);
        assertThat(detector.compare(gh, github.fetch(source("GITHUB", "owner/repo", gh))))
                .extracting(SourceChange::kind).containsExactly("COMMIT_ADDED");
        assertThat(detector.compare(gl, gitlab.fetch(source("GITLAB", "group/sub/repo", gl))))
                .extracting(SourceChange::kind).containsExactly("COMMIT_ADDED");
    }

    @Test void invalidIdentifierCannotChangeDestination() {
        var github = new GitHubSourceClient(json, base, "private", 10);
        assertThatThrownBy(() -> github.fetch(source("GITHUB", "../evil", null))).isInstanceOf(ProviderException.class);
        assertThat(requests).isEmpty();
        assertThatThrownBy(() -> new ProviderTransport("https://evil.test", "api.github.com", Map.of(), json))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private MonitoringSource source(String type, String id, SourceSnapshot snapshot) {
        return new MonitoringSource(1, type, "unused", id, snapshot == null ? 0 : 1, snapshot);
    }
    private String fixture(String path) {
        boolean changed = phase.get() == 1;
        String date = changed ? "2020-01-01T12:00:00Z" : "2020-01-01T10:00:00Z";
        if (path.startsWith("/bad-json")) return "not-json";
        if (phase.get() == 4 && path.equals("/projects/group%2Fsub%2Frepo")) return "{\"visibility\":\"public\",\"empty_repo\":true,\"default_branch\":null}";
        if (path.equals("/repos/owner/repo") || path.equals("/projects/group%2Fsub%2Frepo")) {
            if (phase.get() == 5) return "{\"private\":true,\"visibility\":\"private\"}";
            return "{\"private\":false,\"visibility\":\"public\",\"default_branch\":\"main/branch\"}";
        }
        if (path.endsWith("/commits")) {
            boolean github = path.startsWith("/repos");
            String old = github ? "{\"sha\":\"old\",\"commit\":{\"message\":\"before\",\"committer\":{\"date\":\"2020-01-01T10:00:00Z\"}}}" : "{\"id\":\"old\",\"title\":\"before\",\"committed_date\":\"2020-01-01T10:00:00Z\"}";
            String next = github ? "{\"sha\":\"new\",\"commit\":{\"message\":\"after\",\"committer\":{\"date\":\"2020-01-01T12:00:00Z\"}}}" : "{\"id\":\"new\",\"title\":\"after\",\"committed_date\":\"2020-01-01T12:00:00Z\"}";
            return "[" + (changed ? next + "," : "") + old + "]";
        }
        if (path.endsWith("/issues") || path.endsWith("/pulls") || path.endsWith("/merge_requests")) {
            String state = changed ? (path.endsWith("/issues") ? "closed" : "merged") : "open";
            String merged = changed && path.endsWith("/pulls") ? ",\"merged_at\":\"" + date + "\"" : "";
            return "[{\"number\":1,\"iid\":1,\"title\":\"Task\",\"state\":\"" + state + "\",\"created_at\":\"2020-01-01T09:00:00Z\",\"updated_at\":\"" + date + "\"" + merged + "}]";
        }
        if (path.endsWith("/releases")) {
            String old = "{\"id\":1,\"tag_name\":\"v1\",\"name\":\"v1\",\"published_at\":\"2020-01-01T10:00:00Z\",\"released_at\":\"2020-01-01T10:00:00Z\"}";
            return "[" + (changed ? "{\"id\":2,\"tag_name\":\"v2\",\"name\":\"v2\",\"published_at\":\"2020-01-01T12:00:00Z\",\"released_at\":\"2020-01-01T12:00:00Z\"}," : "") + old + "]";
        }
        if (path.startsWith("/questions/")) {
            String items;
            long old = java.time.Instant.parse("2020-01-01T10:00:00Z").getEpochSecond();
            long next = java.time.Instant.parse("2020-01-01T12:00:00Z").getEpochSecond();
            if (path.endsWith("/answers")) items = "[{\"answer_id\":7,\"creation_date\":" + old + ",\"last_activity_date\":" + (changed ? next : old) + ",\"body\":\"answer\",\"is_accepted\":" + changed + "}]";
            else if (path.endsWith("/comments")) items = changed ? "[{\"comment_id\":9,\"creation_date\":" + (java.time.Instant.now().getEpochSecond() + 1) + ",\"body\":\"new comment\"}]" : "[]";
            else items = "[{\"question_id\":42,\"creation_date\":" + old + ",\"last_activity_date\":" + (changed ? next : old) + ",\"body\":\"" + (changed ? "edited" : "original") + "\",\"title\":\"Question\"}]";
            return "{\"items\":" + items + ",\"has_more\":false,\"quota_remaining\":" + (phase.get() == 2 ? 0 : 100) + (phase.get() == 3 ? ",\"backoff\":60" : "") + "}";
        }
        return "[]";
    }
}
