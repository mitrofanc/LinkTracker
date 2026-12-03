package com.linktracker.application.controller;

import com.linktracker.application.exception.InternalApiException;
import com.linktracker.application.service.MonitoringService;
import com.linktracker.application.dto.monitoring.*;
import com.linktracker.application.model.User;
import com.linktracker.application.service.JwtService;
import com.linktracker.application.repository.UserRepository;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=${TEST_DB_URL}", "spring.datasource.username=${TEST_DB_USERNAME}",
    "spring.datasource.password=${TEST_DB_PASSWORD}", "security.password.pepper=${TEST_PASSWORD_PEPPER}",
    "security.jwt.secret=${TEST_JWT_SECRET}", "spring.data.redis.host=${TEST_REDIS_HOST}",
    "spring.data.redis.port=${TEST_REDIS_PORT}", "internal.api.token=test-internal-token-at-least-32-characters"
})
@AutoConfigureMockMvc
class MonitoringTests {
    private static final String AUTH = "Bearer test-internal-token-at-least-32-characters";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MonitoringService monitoring;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;

    @AfterEach void clean() {
        jdbc.update("DELETE FROM source_changes"); jdbc.update("DELETE FROM source_check_receipts");
        jdbc.update("DELETE FROM monitoring_states"); jdbc.update("DELETE FROM subscriptions");
        jdbc.update("DELETE FROM sources"); jdbc.update("DELETE FROM user_roles"); jdbc.update("DELETE FROM users");
    }

    @Test void serviceApiRejectsMissingWrongAndUserJwtCredentials() throws Exception {
        mvc.perform(get("/internal/monitoring-sources")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/monitoring-sources").header("Authorization", "Bearer wrong"))
                .andExpect(status().isUnauthorized());
        User user = users.saveAndFlush(new User("jwt@example.test", "hash-fixture"));
        mvc.perform(get("/internal/monitoring-sources").header("Authorization", "Bearer " + jwt.issue(user).accessToken()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/monitoring-sources").header("Authorization", AUTH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test void catalogReturnsOnlySubscribedActiveSourcesWithNoPersonalData() throws Exception {
        long source = seed();
        jdbc.update("INSERT INTO sources(type,canonical_url,external_id) VALUES ('GITHUB','https://github.com/unused/repo','unused/repo')");
        mvc.perform(get("/internal/monitoring-sources").header("Authorization", AUTH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].sourceId").value(source)).andExpect(jsonPath("$[0].revision").value(0))
                .andExpect(jsonPath("$[0].userId").doesNotExist()).andExpect(jsonPath("$[0].email").doesNotExist());
        mvc.perform(get("/internal/monitoring-sources").param("afterId", Long.toString(source)).header("Authorization", AUTH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        jdbc.update("UPDATE users SET status='DISABLED'");
        mvc.perform(get("/internal/monitoring-sources/" + source).header("Authorization", AUTH))
                .andExpect(status().isNotFound());
    }

    @Test void baselineIsSavedWithoutEventsAndReplayIsIdempotent() throws Exception {
        long source = seed(); var request = submission(source, 0, "a", false);
        mvc.perform(post("/internal/source-checks").header("Authorization", AUTH)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.baseline").value(true))
                .andExpect(jsonPath("$.revision").value(1)).andExpect(jsonPath("$.changeCount").value(0));
        assertThat(monitoring.accept(request).revision()).isEqualTo(1);
        assertThat(count("source_check_receipts")).isEqualTo(1); assertThat(count("source_changes")).isZero();
        assertThat(monitoring.source(source).snapshot()).isEqualTo(request.snapshot());
        assertThat(monitoring.sources(0, 100).get(0).snapshot()).isNull();
    }

    @Test void changedSnapshotAndEventsCommitTogetherAndDoNotDuplicate() {
        long source = seed(); monitoring.accept(submission(source, 0, "a", false));
        long other = jdbc.queryForObject("""
                INSERT INTO users(email,password_hash,telegram_chat_id,telegram_verified_at)
                VALUES ('other@example.test','hash-fixture',34562,now()) RETURNING id
                """, Long.class);
        jdbc.update("INSERT INTO subscriptions(user_id,source_id) VALUES (?,?)", other, source);
        var request = submission(source, 1, "b", true);
        assertThat(monitoring.accept(request).changeCount()).isEqualTo(1);
        assertThat(monitoring.accept(request).revision()).isEqualTo(2);
        assertThat(count("source_changes")).isEqualTo(1);
        assertThat(count("notifications")).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT telegram_status FROM notifications ORDER BY telegram_status", String.class))
                .containsExactly("PENDING", "SKIPPED");
        assertThat(jdbc.queryForObject("SELECT kind FROM source_changes", String.class)).isEqualTo("COMMIT_ADDED");
        assertThat(monitoring.source(source).revision()).isEqualTo(2);
    }

    @Test void staleRevisionAndReusedCheckIdDoNotOverwriteState() {
        long source = seed(); var first = submission(source, 0, "a", false); monitoring.accept(first);
        var different = new CheckSubmission(first.checkId(), source, 0, snapshot("b"), List.of());
        assertThatThrownBy(() -> monitoring.accept(different)).isInstanceOfSatisfying(InternalApiException.class,
                e -> assertThat(e.status()).isEqualTo(409));
        assertThatThrownBy(() -> monitoring.accept(submission(source, 0, "b", false)))
                .isInstanceOfSatisfying(InternalApiException.class, e -> assertThat(e.status()).isEqualTo(409));
        assertThat(monitoring.source(source).revision()).isEqualTo(1);
    }

    @Test void baselineCannotGenerateHistoricalNotificationsAndPartialSnapshotIsRejected() {
        long source = seed();
        assertThatThrownBy(() -> monitoring.accept(submission(source, 0, "a", true)))
                .isInstanceOfSatisfying(InternalApiException.class, e -> assertThat(e.status()).isEqualTo(400));
        var partial = new SourceSnapshot(Instant.now(), Map.of("COMMIT", new FeedSnapshot("", Map.of())));
        assertThatThrownBy(() -> monitoring.accept(new CheckSubmission(UUID.randomUUID(), source, 0, partial, List.of())))
                .isInstanceOfSatisfying(InternalApiException.class, e -> assertThat(e.status()).isEqualTo(400));
        assertThat(count("monitoring_states")).isZero(); assertThat(count("source_check_receipts")).isZero();
    }

    @Test void failureAfterStateWriteRollsBackStateReceiptAndEvents() {
        long source = seed(); monitoring.accept(submission(source, 0, "a", false));
        jdbc.execute("CREATE FUNCTION reject_test_change() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_test_change BEFORE INSERT ON source_changes FOR EACH ROW EXECUTE FUNCTION reject_test_change()");
        try {
            assertThatThrownBy(() -> monitoring.accept(submission(source, 1, "b", true)))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(monitoring.source(source).revision()).isEqualTo(1);
            assertThat(count("source_check_receipts")).isEqualTo(1); assertThat(count("source_changes")).isZero();
        } finally {
            jdbc.execute("DROP TRIGGER reject_test_change ON source_changes");
            jdbc.execute("DROP FUNCTION reject_test_change()");
        }
    }

    @Test void concurrentResultsHaveOneWinnerAndOneRevisionConflict() throws Exception {
        long source = seed(); monitoring.accept(submission(source, 0, "a", false));
        var one = submission(source, 1, "b", true); var two = submission(source, 1, "c", true);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> acceptAfterBarrier(one, barrier));
            var b = pool.submit(() -> acceptAfterBarrier(two, barrier));
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count("source_changes")).isEqualTo(1); assertThat(monitoring.source(source).revision()).isEqualTo(2);
    }

    private int acceptAfterBarrier(CheckSubmission request, CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try { monitoring.accept(request); return 200; } catch (InternalApiException exception) { return exception.status(); }
    }
    private long count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class); }
    private long seed() {
        long user = jdbc.queryForObject("INSERT INTO users(email,password_hash) VALUES ('monitor@example.test','hash-fixture') RETURNING id", Long.class);
        long source = jdbc.queryForObject("INSERT INTO sources(type,canonical_url,external_id) VALUES ('GITHUB','https://github.com/owner/repo','owner/repo') RETURNING id", Long.class);
        jdbc.update("INSERT INTO subscriptions(user_id,source_id) VALUES (?,?)", user, source); return source;
    }
    private SourceSnapshot snapshot(String version) {
        var item = new ObservedItem("sha", version.repeat(64), "Commit", "https://github.com/owner/repo/commit/sha", "committed", Instant.EPOCH, Instant.EPOCH);
        var feeds = new TreeMap<String,FeedSnapshot>(); feeds.put("COMMIT", new FeedSnapshot("sha", Map.of("sha", item)));
        for (String type : List.of("ISSUE", "PULL_REQUEST", "RELEASE")) feeds.put(type, new FeedSnapshot("", Map.of()));
        return new SourceSnapshot(Instant.now(), feeds);
    }
    private CheckSubmission submission(long source, long revision, String version, boolean changed) {
        var snapshot = snapshot(version); var item = snapshot.feeds().get("COMMIT").items().get("sha");
        var changes = changed ? List.of(new SourceChange("COMMIT_ADDED", item.id(), item.version(), item.title(), item.url(), null, item.state(), item.updatedAt())) : List.<SourceChange>of();
        return new CheckSubmission(UUID.randomUUID(), source, revision, snapshot, changes);
    }
}
