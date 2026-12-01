package dev.agentsmaster.runner.run;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runner.queue.JdbcRunQueue;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The cleanup contract against the real schema: every write failure keeps the run recoverable, a
 * never-launched stop needs no supervisor, and an awaiting entry may record the stop proof but never a
 * terminal ahead of the executor.
 *
 * <p>The two write failures are injected with real PostgreSQL triggers (sequences make one-shot failures
 * survive the aborted statement) rather than by throwing from the Java port. The retry is then the same
 * production path, and the assertions cover the whole retained candidate, not only its reason.
 */
class RunCleanupServiceIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;

    private RunJournal journal;
    private TaskRunRepository runs;
    private JdbcRunQueue queue;
    private RunControlGate gate;
    private FakeSupervisor supervisor;
    private RunCleanupService cleanup;
    private final AtomicInteger wakes = new AtomicInteger();
    private UUID projectId;
    private UUID conversationId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "cleanup_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        installFailureInjection();
    }

    @AfterEach
    void cleanupSchema() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    /**
     * Two sequences make the injected failure one-shot: a sequence is not transactional, so the failed
     * update still consumes its value. A value of 1 fails the next write; the test then resets it to a
     * high value for the retry.
     */
    private void installFailureInjection() {
        jdbc.execute("create sequence cleanup_stopped_fail start 100");
        jdbc.execute("create sequence cleanup_terminal_fail start 100");
        jdbc.execute("""
            create function cleanup_fail() returns trigger language plpgsql as $$
            begin
              if NEW.stopped_at is distinct from OLD.stopped_at
                 and nextval('cleanup_stopped_fail') = 1 then
                raise exception 'injected stopped_at failure';
              end if;
              if NEW.state = 'ENDED' and OLD.state <> 'ENDED'
                 and nextval('cleanup_terminal_fail') = 1 then
                raise exception 'injected terminal failure';
              end if;
              return NEW;
            end $$""");
        jdbc.execute("create trigger cleanup_fail before update on task_run "
            + "for each row execute function cleanup_fail()");
    }

    @BeforeEach
    void fixture() {
        database();
        jdbc.execute("select setval('cleanup_stopped_fail', 100, false)");
        jdbc.execute("select setval('cleanup_terminal_fail', 100, false)");
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        runs = new TaskRunRepository(jdbc);
        queue = new JdbcRunQueue(jdbc, runs, new TransactionTemplate(new DataSourceTransactionManager(source)));
        gate = new RunControlGate();
        supervisor = new FakeSupervisor();
        cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate,
            wakes::incrementAndGet);
        projectId = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(projectId, "alpha", "/srv/alpha", null, "fixture", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "fixture", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    @Test
    void unconfirmedStopRetriesWithoutResubmittingPrompt() {
        UUID runId = submit();
        assertTrue(queue.claimNext(projectId, 1).isPresent());
        long messagesBefore = messageCount();
        supervisor.outcome = StopOutcome.unconfirmed("no handle in this JVM");

        var stopService = new RunStopService(runs, new LiveDrivers(), gate, cleanup);
        assertEquals(RunStopService.Outcome.UNCONFIRMED, stopService.stop(runId));

        var requested = run(runId);
        assertEquals(TaskRunRepository.STOPPING, requested.state());
        assertNull(requested.endReason());
        assertNull(requested.stoppedAt());
        assertEquals(1, cleanup.pendingCount());
        assertEquals(1, supervisor.stops.size());

        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        cleanup.retryPending();

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertEquals("stop_confirmed", stored.nativeOutcome());
        assertNotNull(stored.stoppedAt());
        assertEquals(0, cleanup.pendingCount());
        assertEquals(messagesBefore, messageCount(), "retrying the stop never re-submits the user prompt");
        assertEquals(0, eventCount(), "no synthetic or replayed native frame was written");
        assertEquals(1, wakes.get());
    }

    @Test
    void stopFactWriteFailureRecoversThroughTheSameRetry() {
        UUID runId = submit();
        assertTrue(queue.claimNext(projectId, 1).isPresent());
        jdbc.execute("select setval('cleanup_stopped_fail', 1, false)");
        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);

        cleanup.finish(runId, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(runId));
        assertNull(run(runId).stoppedAt(), "the failed SQL released nothing");
        assertFalse(run(runId).terminal());
        assertTrue(occupying(), "the claimed run still owns its slot");
        assertEquals(0, supervisor.releases.size(), "no handle is released without both facts");
        assertEquals(0, wakes.get());

        jdbc.execute("select setval('cleanup_stopped_fail', 100, false)");
        cleanup.retryPending();

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertNotNull(stored.stoppedAt());
        assertFalse(cleanup.isPending(runId));
        assertEquals(List.of(runId.toString()), supervisor.releases);
        assertEquals(1, wakes.get());
        assertEquals(2, supervisor.stops.size(), "the retry repeats the same stop, not the prompt");
    }

    @Test
    void terminalWriteFailureRecoversWithTheWholeCandidate() {
        UUID runId = submit();
        assertTrue(queue.claimNext(projectId, 1).isPresent());
        jdbc.execute("select setval('cleanup_terminal_fail', 1, false)");
        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        var integrity = new TaskRunRepository.OutputIntegrity(false, EofState.CLEAN, 0, true);
        var candidate = new SettlementIntent(RunEndReason.COMPLETED, "native_done", integrity);

        cleanup.finish(runId, candidate, ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(runId));
        assertNotNull(run(runId).stoppedAt(), "the stop proof is durable even though the ending failed");
        assertFalse(run(runId).terminal());
        assertTrue(occupying());
        assertEquals(0, supervisor.releases.size());
        assertEquals(0, wakes.get());

        jdbc.execute("select setval('cleanup_terminal_fail', 100, false)");
        // A stale registration must not replace the complete R01 candidate.
        cleanup.finish(runId, new SettlementIntent(RunEndReason.UNKNOWN, "dispatch_failed", null),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryPending();

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertEquals("native_done", stored.nativeOutcome());
        assertEquals(EofState.CLEAN, stored.output().eof());
        assertEquals(0, stored.output().droppedFrames());
        assertTrue(stored.output().complete(), "the whole integrity candidate survived the retry");
        assertFalse(cleanup.isPending(runId));
        assertEquals(1, wakes.get());
    }

    @Test
    void queuedCancelKeepsCancelledBeforeStartAndNeedsNoSupervisor() {
        UUID runId = submit();
        var stopService = new RunStopService(runs, new LiveDrivers(), gate, cleanup);

        assertEquals(RunStopService.Outcome.STOPPED, stopService.stop(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertEquals("cancelled_before_start", stored.nativeOutcome());
        assertNull(stored.stoppedAt(), "a run that was never claimed has no process to prove gone");
        assertEquals(0, supervisor.stops.size());
        assertEquals(0, cleanup.pendingCount());
    }

    @Test
    void awaitingExecutorRecordsTheStopProofButWaitsForTheTerminal() {
        UUID runId = submit();
        assertTrue(queue.claimNext(projectId, 1).isPresent());
        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);

        cleanup.awaitExecutor(runId,
            new SettlementIntent(RunEndReason.COMPLETED, "native_done", null),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryPending();

        assertTrue(cleanup.isPending(runId));
        assertNotNull(run(runId).stoppedAt());
        assertFalse(run(runId).terminal(), "the scanner does not settle ahead of the executor");

        cleanup.executorSettled(runId,
            new SettlementIntent(RunEndReason.COMPLETED, "native_done", null));
        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertFalse(cleanup.isPending(runId));
    }

    private UUID submit() {
        return new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "key-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID()).runId();
    }

    private TaskRunRepository.TaskRun run(UUID runId) {
        return runs.find(runId).orElseThrow();
    }

    private boolean occupying() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from task_run where started_at is not null "
                + "and (state <> 'ENDED' or stopped_at is null))", Boolean.class));
    }

    private long messageCount() {
        return jdbc.queryForObject("select count(*) from message", Long.class);
    }

    private long eventCount() {
        return jdbc.queryForObject("select count(*) from event", Long.class);
    }

    private static SettlementIntent cancelled(String outcome) {
        return new SettlementIntent(RunEndReason.CANCELLED, outcome, null);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    private static final class FakeSupervisor implements ProcessSupervisor {
        final List<String> stops = new CopyOnWriteArrayList<>();
        final List<String> releases = new CopyOnWriteArrayList<>();
        volatile StopOutcome outcome = StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("cleanup never launches");
        }

        @Override public StopOutcome stop(String runId) {
            stops.add(runId);
            return outcome;
        }

        @Override public void release(String runId) {
            releases.add(runId);
        }

        @Override public EndFacts endFacts(String runId) {
            return EndFacts.unknown();
        }
    }
}
