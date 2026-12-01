package dev.agentsmaster.web;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.process.TaskRunFacts;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The startup sweep's journal path against the real schema. The sweep used to write the terminal row
 * directly, which made the interruption a second write path that skipped projection and decision expiry.
 * This suite proves the delegated settlement commits all three facts together and stays idempotent when
 * the sweep runs again.
 */
class StartupReaperJournalIT {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private RunJournal journal;
    private TaskRunRepository runs;
    private UUID projectId;
    private UUID conversationId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "reaper_" + UUID.randomUUID().toString().replace("-", "");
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
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        runs = new TaskRunRepository(jdbc);
        projectId = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    @Test
    void startupInterruptionProjectsTextAndExpiresDecisions() {
        UUID runId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).reserve(journal, runId, projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "key-" + runId, "agentsmaster-run-" + runId);
        // The claim is explicit since R02: the send intent no longer promotes a queued run, so this
        // fixture states the started fact the startup sweep is about.
        assertTrue(runs.markStarted(runId), "the fixture owns the project slot before it collects output");
        assertTrue(journal.beginSend(runId));
        journal.append(runId, List.of(new RunJournal.EventDraft(UUID.randomUUID(),
            RunEventRepository.TEXT_DELTA, Instant.parse("2026-10-22T02:00:00Z"),
            JSON.createObjectNode().put("text", "the reply"))));
        var decisions = new DecisionRepository(jdbc);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        decisions.insert(first, runId, JSON.createObjectNode().put("id", "1"), "question", "First?",
            JSON.createArrayNode(), null);
        decisions.insert(second, runId, JSON.createObjectNode().put("id", "2"), "question", "Second?",
            JSON.createArrayNode(), null);

        var reaper = new StartupReaper(new TaskRunFacts(runs, journal), new AbsentSupervisor());
        var inventory = reaper.inventory();
        assertEquals(List.of(runId), inventory.stream().map(StartupReaper.StartedRun::runId).toList(),
            "the inventory names the run that still owns execution, and only that one");
        var report = reaper.reap(inventory);
        assertTrue(report.pending().isEmpty(), "a provably absent process leaves nothing pending");
        var stored = runs.find(runId).orElseThrow();
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.INTERRUPTED, stored.endReason());
        assertEquals("interrupted_at_startup", stored.nativeOutcome());
        assertEquals(List.of("the reply"), jdbc.queryForList(
            "select body from message where run_id=? and role='agent'", String.class, runId),
            "the startup terminal projects the collected text exactly once");
        assertEquals(List.of("EXPIRED", "EXPIRED"), jdbc.queryForList(
            "select delivery_state from decision where run_id=? order by requested_at, decision_id",
            String.class, runId), "every open question of the interrupted run is invalidated");
        long terminalRevision = stored.revision();

        var repeat = new StartupReaper(new TaskRunFacts(runs, journal), new AbsentSupervisor());
        var secondInventory = repeat.inventory();
        assertTrue(secondInventory.isEmpty(),
            "a run whose ending and stop fact both committed is no longer part of a startup sweep");
        repeat.reap(secondInventory);

        assertEquals(1, jdbc.queryForObject(
            "select count(*) from message where run_id=? and role='agent'", Integer.class, runId),
            "a repeated sweep must not project a second reply");
        assertEquals(terminalRevision, runs.find(runId).orElseThrow().revision(),
            "a repeated sweep must not allocate another terminal revision");
    }

    /**
     * The row a restart must not touch: an ending and a stop fact are both committed, so the run holds
     * nothing. The inventory is the durable occupancy predicate, not "every history row".
     */
    @Test
    void aReleasedRunIsNotPartOfTheStartupInventory() {
        UUID released = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).reserve(journal, released, projectId, conversationId, "finished already", JSON.createObjectNode(),
            "key-" + released, "agentsmaster-run-" + released);
        assertTrue(runs.markStarted(released));
        assertTrue(journal.settle(released, RunEndReason.COMPLETED, "SUCCEEDED").isPresent());
        assertTrue(runs.recordStopped(released));

        var reaper = new StartupReaper(new TaskRunFacts(runs, journal), new AbsentSupervisor());
        assertTrue(reaper.inventory().isEmpty(), "a finished run is history, not startup work");
    }

    /** The previous process is provably gone: the sweep may release the row without launching anything. */
    private static final class AbsentSupervisor implements ProcessSupervisor {
        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("the startup sweep never launches");
        }
        @Override public StopOutcome stop(String runId) { return StopOutcome.unconfirmed("not needed"); }
        @Override public EndFacts endFacts(String runId) { return EndFacts.unknown(); }
        @Override public Optional<Boolean> present(String runId) { return Optional.of(false); }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
