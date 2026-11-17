package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// One isolated HTTP client per provider. Neither redirects nor credentials cross hosts.
public class ProviderTransport {
    private final RestClient client;
    private final ObjectMapper json;
    private final String base;
    private volatile Instant retryAt = Instant.EPOCH;

    public ProviderTransport(String base, String allowedHost, Map<String, String> headers, ObjectMapper json) {
        URI uri = URI.create(base);
        boolean localStub = "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
        if ((!localStub && !("https".equals(uri.getScheme()) && allowedHost.equals(uri.getHost())))
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Provider base URL must use its fixed host or a local test stub");
        }
        this.base = base.replaceAll("/+$", "");
        this.json = json;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        var builder = RestClient.builder().requestFactory(factory)
                .defaultHeader("Accept", "application/json").defaultHeader("User-Agent", "LinkTracker/1");
        headers.forEach((key, value) -> { if (value != null && !value.isBlank()) builder.defaultHeader(key, value); });
        this.client = builder.build();
    }

    public JsonNode get(String path) { return get(path, false); }

    public JsonNode get(String path, boolean allowEmptyGitRepository) {
        if (Instant.now().isBefore(retryAt)) {
            throw new ProviderException("PROVIDER_BACKOFF", 503, Math.max(1, Duration.between(Instant.now(), retryAt).toSeconds()));
        }
        try {
            return client.get().uri(URI.create(base + path)).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status == 409 && allowEmptyGitRepository) {
                    byte[] body = response.getBody().readNBytes(4096);
                    try {
                        if ("Git Repository is empty.".equals(json.readTree(body).path("message").asText())) {
                            return tools.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
                        }
                    } catch (tools.jackson.core.JacksonException ignored) { }
                    throw new ProviderException("UNEXPECTED_PROVIDER_STATUS", 502, 0);
                }
                if (status == 404) throw new ProviderException("SOURCE_NOT_FOUND", 404, 0);
                if (status == 429 || (status == 403 && "0".equals(response.getHeaders().getFirst("X-RateLimit-Remaining")))) {
                    long wait = retrySeconds(response.getHeaders().getFirst("Retry-After"));
                    String reset = response.getHeaders().getFirst("X-RateLimit-Reset");
                    if (reset != null) { try { wait = Math.max(wait, Long.parseLong(reset) - Instant.now().getEpochSecond()); } catch (NumberFormatException ignored) { } }
                    retryAt = Instant.now().plusSeconds(wait);
                    throw new ProviderException("PROVIDER_RATE_LIMITED", 503, wait);
                }
                if (status == 401 || status == 403) throw new ProviderException("PROVIDER_ACCESS_DENIED", 502, 0);
                if (status >= 500) throw new ProviderException("PROVIDER_UNAVAILABLE", 503, 30);
                if (status != 200) throw new ProviderException("UNEXPECTED_PROVIDER_STATUS", 502, 0);
                byte[] bytes = response.getBody().readNBytes(4 * 1024 * 1024 + 1);
                if (bytes.length > 4 * 1024 * 1024) throw ProviderException.invalidResponse();
                JsonNode data;
                try { data = json.readTree(bytes); }
                catch (tools.jackson.core.JacksonException invalid) { throw ProviderException.invalidResponse(); }
                if (data == null || data.isNull()) throw ProviderException.invalidResponse();
                return data;
            });
        } catch (ProviderException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new ProviderException("PROVIDER_REQUEST_FAILED", 503, 30);
        }
    }

    private static long retrySeconds(String value) {
        if (value == null) return 60;
        try { return Math.max(1, Long.parseLong(value)); }
        catch (NumberFormatException ignored) {
            try { return Math.max(1, Duration.between(Instant.now(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toSeconds()); }
            catch (RuntimeException invalid) { return 60; }
        }
    }
}
