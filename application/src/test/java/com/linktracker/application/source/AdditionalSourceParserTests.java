package com.linktracker.application.source;

import com.linktracker.application.source.implementation.*;
import com.linktracker.application.exception.InvalidSourceUrlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class AdditionalSourceParserTests {
    @Test void nestedGitLabPathAndStackOverflowSlugHaveCanonicalIdentity() {
        var gitlab = new GitLabSourceParser().parse(" HTTPS://GITLAB.COM/Group/Sub/Project.git/ ");
        assertThat(gitlab.externalId()).isEqualTo("Group/Sub/Project");
        assertThat(gitlab.canonicalUrl()).isEqualTo("https://gitlab.com/Group/Sub/Project");
        var stack = new StackOverflowSourceParser().parse("https://stackoverflow.com/questions/00042/some-question/");
        assertThat(stack.externalId()).isEqualTo("42");
        assertThat(stack.canonicalUrl()).isEqualTo("https://stackoverflow.com/questions/42");
        assertThat(new StackOverflowSourceParser().parse("https://stackoverflow.com/q/42")).isEqualTo(stack);
    }
    @ParameterizedTest
    @ValueSource(strings={"https://gitlab.com/group", "https://gitlab.com/group/repo/-/issues/1",
        "https://gitlab.com/group/../repo", "https://gitlab.com/group/repo.git.git", "https://gitlab.com/group%2Frepo",
        "https://user@github.com/group/repo", "https://gitlab.com:443/group/repo", "https://gitlab.com/group/repo?x=1"})
    void rejectsUnsupportedGitLabForms(String url) {
        assertThatThrownBy(() -> new GitLabSourceParser().parse(url)).isInstanceOf(InvalidSourceUrlException.class);
    }
    @ParameterizedTest
    @ValueSource(strings={"https://stackoverflow.com/a/42", "https://stackoverflow.com/questions/0/title",
        "https://stackoverflow.com/questions/42/title#answer", "https://stackoverflow.com/questions/42/title/extra",
        "https://stackoverflow.com.evil.test/questions/42", "https://stackoverflow.com/questions/9223372036854775808"})
    void rejectsUnsupportedQuestionForms(String url) {
        assertThatThrownBy(() -> new StackOverflowSourceParser().parse(url)).isInstanceOf(InvalidSourceUrlException.class);
    }
}
