package com.linktracker.application.client;

import com.linktracker.application.exception.InternalApiException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

public class InternalHttpClient {
    private final RestClient client;
    private final ObjectMapper json;
    private final String base;
    private final String token;
    public InternalHttpClient(String base, String token, ObjectMapper json) {
        URI uri = URI.create(base);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Invalid internal service base URL");
        }
        this.base = base.replaceAll("/+$", ""); this.token = token; this.json = json;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(60));
        client = RestClient.builder().requestFactory(factory).build();
    }
    public <T> T request(HttpMethod method, String path, Object body, Class<T> type) {
        if (token.length() < 32) throw new InternalApiException(503, "INTERNAL_API_NOT_CONFIGURED");
        try {
            var request = client.method(method).uri(URI.create(base + path))
                    .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
            if (body != null) request.body(json.writeValueAsString(body));
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                if (status == 409 || status == 404 || status == 400) throw new InternalApiException(status, "INTERNAL_REQUEST_REJECTED");
                if (status < 200 || status >= 300) throw new InternalApiException(503, "INTERNAL_SERVICE_UNAVAILABLE");
                byte[] bytes = response.getBody().readNBytes(4 * 1024 * 1024 + 1);
                if (bytes.length > 4 * 1024 * 1024) throw new InternalApiException(502, "INTERNAL_RESPONSE_TOO_LARGE");
                return json.readValue(bytes, type);
            });
        } catch (InternalApiException exception) { throw exception; }
        catch (RuntimeException exception) { throw new InternalApiException(503, "INTERNAL_SERVICE_UNAVAILABLE"); }
    }
}
