package com.linktracker.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NotificationLabelsTests {
    @Test
    void formatsTrustedLinkAndEscapesProviderText() {
        assertThat(NotificationLabels.telegramMessage("COMMIT_ADDED", "<b>A & B</b>",
                "https://github.com/owner/repo?first=1&second=2"))
                .contains("<b>🔔 Новый коммит</b>", "&lt;b&gt;A &amp; B&lt;/b&gt;",
                        "href=\"https://github.com/owner/repo?first=1&amp;second=2\"")
                .doesNotContain("<b>A");
        assertThat(NotificationLabels.telegramMessage("ANSWER_CREATED", "Title", "https://github.com.evil.test/path"))
                .doesNotContain("href=");
    }
}
