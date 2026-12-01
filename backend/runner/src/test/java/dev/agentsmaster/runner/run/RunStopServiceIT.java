package dev.agentsmaster.runner.run;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The stop path against the real schema (T1.10).
 *
 * <p>What this suite can prove: a stop that never had a process ends the run directly; a confirmed stop
 * writes both the stop fact and the cancellation; an unconfirmed stop writes neither; and an ending that
 * already exists is never replaced. It cannot prove that a real process group dies — the supervisor is a
 * fake whose only job is to answer with one of the two verdicts.
 */
class RunStopServiceIT {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path projectDirectory;

    private RunJournal journal;
    private TaskRunRepository runs;
    private UUID projectId;
    private UUID conversationId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "stopper_" + UUID.randomUUID().toString().replace("-", "");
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
        new ProjectRepository(jdbc).insert(projectId, "alpha", projectDirectory.toAbsolutePath().toString(),
            null, "fixture", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "fixture", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    @Test void aQueuedRunThatNeverStartedIsCancelledWithoutAProcessToStop() {
        var runId = submit();
        var supervisor = new RecordingSupervisor();

        assertEquals(RunStopService.Outcome.STOPPED, service(supervisor).stop(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertEquals("cancelled_before_start", stored.nativeOutcome());
        assertNull(stored.stoppedAt(), "no process group existed, so no stop was proven");
        assertTrue(supervisor.stops.isEmpty(), "there was nothing to stop");
    }

    @Test void aRunningRunWhoseGroupIsConfirmedStoppedEndsCancelledAndStopped() {
        var runId = submit();
        assertTrue(runs.markStarted(runId));
        var supervisor = new RecordingSupervisor()
            .answerWith(StopOutcome.stopped(StopOutcome.Method.TERMINATE));

        assertEquals(RunStopService.Outcome.STOPPED, service(supervisor).stop(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertEquals("stop_confirmed", stored.nativeOutcome());
        assertNotNull(stored.stoppedAt(), "a confirmed stop is written as its own fact");
        assertNotNull(stored.stopRequestedAt());
        assertEquals(List.of(runId.toString()), supervisor.stops);
    }

    @Test void anUnconfirmedStopWritesNeitherAnEndingNorAStopFact() {
        var runId = submit();
        assertTrue(runs.markStarted(runId));
        var supervisor = new RecordingSupervisor()
            .answerWith(StopOutcome.unconfirmed("the tree is still alive"));

        assertEquals(RunStopService.Outcome.UNCONFIRMED, service(supervisor).stop(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.STOPPING, stored.state(), "the run keeps its project's execution right");
        assertNull(stored.endReason(), "an unconfirmed stop is not an outcome (I2)");
        assertNull(stored.stoppedAt(), "and it is not a stop proof either");
        assertEquals(List.of(runId.toString()), supervisor.stops);
    }

    @Test void anAlreadyEndedRunIsReportedAsEndedAndLeftExactlyAsItWas() {
        var runId = submit();
        assertTrue(runs.markStarted(runId));
        journal.settle(runId, RunEndReason.COMPLETED, "native_done");
        var supervisor = new RecordingSupervisor()
            .answerWith(StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED));

        assertEquals(RunStopService.Outcome.ALREADY_ENDED, service(supervisor).stop(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.COMPLETED, stored.endReason(), "an existing ending is never re-decided");
        assertEquals("native_done", stored.nativeOutcome());
        assertNull(stored.stoppedAt());
        assertTrue(supervisor.stops.isEmpty(), "a run that already ended has nothing to stop");
    }

    @Test void stopRacingClaimUsesReturnedStartedFact() throws Exception {
        var runId = submit();
        var supervisor = new RecordingSupervisor()
            .answerWith(StopOutcome.unconfirmed("the claim already owns a process"));
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var stopping = transactions.execute(status -> {
                assertTrue(runs.markStarted(runId));
                // A second connection can read the old QUEUED version while the genuine claim holds the row.
                var task = executor.submit(() -> service(supervisor).stop(runId));
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
                while (!jdbc.queryForObject("""
                    select exists(select 1 from pg_locks where not granted and locktype='transactionid'
                        and transactionid=pg_current_xact_id()::text::xid)
                    """, Boolean.class)) {
                    assertTrue(System.nanoTime() < deadline, "stop did not wait on the claim transaction");
                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                }
                return task;
            });
            assertEquals(RunStopService.Outcome.UNCONFIRMED,
                stopping.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }

        var stored = run(runId);
        assertNotNull(stored.startedAt(), "the claim won the race, so the run did have a process");
        assertEquals(TaskRunRepository.STOPPING, stored.state(), "an unproven stop keeps the slot");
        assertNull(stored.endReason());
        assertNull(stored.stoppedAt());
        assertEquals(List.of(runId.toString()), supervisor.stops,
            "the returned started fact forbids the zero-launch shortcut");
    }

    @Test void anUnknownRunIsReportedAsNotFound() {
        assertEquals(RunStopService.Outcome.NOT_FOUND,
            service(new RecordingSupervisor()).stop(UUID.randomUUID()));
    }

    private RunStopService service(ProcessSupervisor supervisor) {
        var gate = new RunControlGate();
        var cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate);
        return new RunStopService(runs, new LiveDrivers(), gate, cleanup);
    }

    private UUID submit() {
        return new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "do the thing",
            JSON.createObjectNode().put("providerId", "fixture"),
            "key-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID()).runId();
    }

    private TaskRunRepository.TaskRun run(UUID runId) {
        var found = runs.find(runId);
        assertTrue(found.isPresent());
        return found.get();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    /** A supervisor whose stop answer is the test's whole input; a launch never happens here. */
    private static final class RecordingSupervisor implements ProcessSupervisor {
        private final List<String> stops = new CopyOnWriteArrayList<>();
        private volatile StopOutcome outcome = StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);

        RecordingSupervisor answerWith(StopOutcome outcome) {
            this.outcome = outcome;
            return this;
        }

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("the stop path never launches");
        }

        @Override public StopOutcome stop(String runId) {
            stops.add(runId);
            return outcome;
        }

        @Override public EndFacts endFacts(String runId) { return EndFacts.unknown(); }
    }
}
