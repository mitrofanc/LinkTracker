package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.exception.ProviderException;
import com.linktracker.scrapper.dto.monitoring.ObservedItem;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import tools.jackson.databind.JsonNode;

public final class ProviderData {
    private ProviderData() { }
    static java.util.List<String> topics(JsonNode node) {
        if (!node.isArray()) return null;
        var topics = new java.util.TreeSet<String>();
        for (JsonNode value : node) {
            if (!value.isString()) continue;
            String topic = value.asText().strip().toLowerCase(java.util.Locale.ROOT);
            if (topic.matches("[a-z0-9][a-z0-9._+#-]{0,63}")) topics.add(topic);
        }
        return topics.stream().limit(32).toList();
    }
    public static String text(JsonNode node, String pointer) {
        var value = node.at(pointer);
        if (value.isMissingNode() || value.isNull() || !value.isValueNode() || value.asText().isBlank()) throw ProviderException.invalidResponse();
        return value.asText();
    }
    public static String optional(JsonNode node, String pointer) {
        var value = node.at(pointer);
        return value.isMissingNode() || value.isNull() ? "" : value.asText();
    }
    public static Instant time(JsonNode node, String pointer) {
        try {
            var value = node.at(pointer);
            return value.isNumber() ? Instant.ofEpochSecond(value.asLong()) : Instant.parse(text(node, pointer));
        } catch (RuntimeException exception) { throw ProviderException.invalidResponse(); }
    }
    public static String digest(String... values) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) digest.update((value.length() + ":" + value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    public static ObservedItem item(String id, String title, String url, String state,
            Instant created, Instant updated, String... versionFields) {
        String label = title.length() > 300 ? title.substring(0, 300) : title;
        return new ObservedItem(id, digest(versionFields), label, url, state, created, updated);
    }
    public static String encoded(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
