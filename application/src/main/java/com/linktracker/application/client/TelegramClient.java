package com.linktracker.application.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class TelegramClient {
    private final RestClient client;
    private final ObjectMapper json;
    private final String base;
    private final String username;

    public TelegramClient(ObjectMapper json, @Value("${telegram.token:}") String token,
            @Value("${telegram.username:}") String username,
            @Value("${telegram.api-base:https://api.telegram.org}") String endpoint) {
        this.json = json;
        this.username = username.replaceFirst("^@", "");
        if (!token.isBlank() && !token.matches("[0-9]+:[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid Telegram bot token format");
        }
        if (!token.isBlank() && !this.username.matches("[A-Za-z0-9_]{5,32}")) {
            throw new IllegalArgumentException("Set a valid Telegram bot username");
        }
        URI uri = URI.create(endpoint);
        if (!(endpoint.equals("https://api.telegram.org") || ("http".equals(uri.getScheme())
                && "127.0.0.1".equals(uri.getHost()) && uri.getPort() > 0 && uri.getRawPath().isEmpty()
                && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null))) {
            throw new IllegalArgumentException("Invalid Telegram API endpoint");
        }
        base = token.isBlank() ? null : endpoint + "/bot" + token + "/";
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(7));
        client = RestClient.builder().requestFactory(factory).build();
    }

    public boolean enabled() { return base != null; }

    public String link(String code) { return "https://t.me/" + username + "?start=" + code; }

    public JsonNode updates(long offset) {
        return request("getUpdates", Map.of("offset", offset, "timeout", 3, "limit", 50,
                "allowed_updates", List.of("message")));
    }

    public void sendHtml(long chatId, String message) {
        request("sendMessage", Map.of("chat_id", chatId, "text", message, "parse_mode", "HTML",
                "link_preview_options", Map.of("is_disabled", true)));
    }

    private JsonNode request(String method, Map<String, Object> payload) {
        try {
            return client.post().uri(URI.create(base + method)).contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(payload)).exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] bytes = response.getBody().readNBytes(1024 * 1024 + 1);
                        if (bytes.length > 1024 * 1024) throw new TelegramFailure(0, 0);
                        JsonNode body = json.readTree(bytes);
                        if (status >= 200 && status < 300 && body.path("ok").asBoolean(false) && body.hasNonNull("result")) {
                            return body.path("result");
                        }
                        int code = body.path("error_code").asInt(status);
                        throw new TelegramFailure(code >= 400 && code <= 599 ? code : 0,
                                body.path("parameters").path("retry_after").asLong(0));
                    });
        } catch (TelegramFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new TelegramFailure(0, 0);
        }
    }

    public static final class TelegramFailure extends RuntimeException {
        private final int code;
        private final long retryAfter;

        public TelegramFailure(int code, long retryAfter) {
            super("Telegram API request failed");
            this.code = code;
            this.retryAfter = retryAfter;
        }

        public int code() { return code; }

        public long retryAfter() { return retryAfter; }
    }
}
