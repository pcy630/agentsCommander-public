package dev.agentsmaster.persistence;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.domain.RunEndReason;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The two queries the startup sweep reads and writes (T1.9), against the real schema. Both are cheap to
 * get wrong in a way no fake would catch: the sweep input must include settled rows (A1 releases them) and
 * the interruption must obey the terminal biconditional rather than write a half-ended row.
 */
class StartupRunQueriesIT {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TaskRunRepository runs;
    private RunJournal journal;
    private ProjectRepository projects;
    private UUID projectId;
    private UUID conversationId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "startup_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach
    void cleanup() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        runs = new TaskRunRepository(jdbc);
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        projects = new ProjectRepository(jdbc);
        projectId = UUID.randomUUID();
        projects.insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    private UUID run(String key) {
        UUID runId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).reserve(journal, runId, projectId, conversationId,
            "do the thing", JSON.createObjectNode(), key,
            "agentsmaster-run-" + runId);
        return runId;
    }

    @Test void theSweepInputContainsOnlyStartedRunsThatStillOwnCapacity() {
        UUID queued = run("queued");
        UUID running = run("running");
        assertTrue(runs.markStarted(running));
        UUID ended = run("ended");
        assertTrue(runs.markStarted(ended));
        runs.settle(ended, RunEndReason.COMPLETED, "SUCCEEDED");
        UUID released = run("released");
        assertTrue(runs.markStarted(released));
        runs.settle(released, RunEndReason.COMPLETED, "SUCCEEDED");
        runs.recordStopped(released);

        var started = runs.listOccupyingStarted();
        assertEquals(2, started.size(), "a queued run never held execution, a released one holds nothing now");
        assertTrue(started.stream().noneMatch(row -> row.runId().equals(queued)));
        assertTrue(started.stream().noneMatch(row -> row.runId().equals(released)),
            "both facts committed: the history row is not part of a startup sweep");
        var byId = java.util.Map.of(started.get(0).runId(), started.get(0), started.get(1).runId(), started.get(1));
        assertFalse(byId.get(running).terminal());
        assertTrue(byId.get(ended).terminal(), "the sweep must see settled rows to release their stop fact");
        assertFalse(byId.get(ended).stopped());
    }

    @Test void interruptingAnUnsettledRunEndsItWithTheMarkerAndOneMoreRevision() {
        UUID runId = run("interrupt");
        assertTrue(runs.markStarted(runId));
        long before = runs.find(runId).orElseThrow().revision();
        // The terminal write goes through the journal so the projection and decision expiry can join it.
        assertTrue(journal.settle(runId, RunEndReason.INTERRUPTED, "interrupted_at_startup").isPresent());
        var stored = runs.find(runId).orElseThrow();
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.INTERRUPTED, stored.endReason());
        assertEquals("interrupted_at_startup", stored.nativeOutcome());
        assertEquals(before + 1, stored.revision(), "the terminal row occupies one revision");
        assertNotNull(stored.endedAt());
        assertNull(stored.stoppedAt(), "advancing the row is not the same fact as the process being gone");
    }

    @Test void interruptingASettledRunChangesNothing() {
        UUID runId = run("settled");
        assertTrue(runs.markStarted(runId));
        runs.settle(runId, RunEndReason.COMPLETED, "SUCCEEDED");
        var before = runs.find(runId).orElseThrow();

        assertTrue(journal.settle(runId, RunEndReason.INTERRUPTED, "interrupted_at_startup").isEmpty(),
            "a settled run is never re-decided");
        var after = runs.find(runId).orElseThrow();
        assertEquals(RunEndReason.COMPLETED, after.endReason());
        assertEquals("SUCCEEDED", after.nativeOutcome());
        assertEquals(before.revision(), after.revision());
    }

    @Test void interruptingKeepsRealNativeEvidence() {
        UUID runId = run("evidence");
        assertTrue(runs.markStarted(runId));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
            jdbc.update("update task_run set native_outcome='agent_error' where run_id=?", runId));
        UUID evidence = UUID.randomUUID();
        var terminal = new RunJournal.EventDraft(evidence, "turn.failed", java.time.Instant.now(),
            JSON.createObjectNode().put("detail", "agent_error"));
        assertEquals(1, journal.append(runId, java.util.List.of(terminal)));
        String recorded = jdbc.queryForObject("select payload->>'detail' from event where event_id=? and run_id=?",
            String.class, evidence, runId);
        assertEquals("agent_error", recorded);

        assertTrue(journal.settle(runId, RunEndReason.INTERRUPTED, recorded).isPresent());
        assertTrue(journal.settle(runId, RunEndReason.INTERRUPTED, "interrupted_at_startup").isEmpty());
        assertEquals("agent_error", runs.find(runId).orElseThrow().nativeOutcome(),
            "the marker only fills a gap, it never replaces what the native side said");
    }
}
