package dev.agentsmaster.runner.run;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.queue.JdbcRunQueue;
import dev.agentsmaster.runner.queue.QueueEntry;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The production dispatch path against the real schema (T1.10).
 *
 * <p>What this suite can prove, and nothing more:
 *
 * <ul>
 *   <li>a queued run whose provider is installed and whose project directory exists reaches exactly one
 *       launch, one handshake, one session and one turn, and ends as {@code ENDED}/{@code COMPLETED} with a
 *       contiguous event sequence, a native acknowledgement and one persisted question;</li>
 *   <li>a provider the installation does not have settles the run as unsupported without the supervisor
 *       ever seeing a launch — the refusal happens before any process exists;</li>
 *   <li>a run that lost the send intent to a stop is neither launched nor given a second ending.</li>
 * </ul>
 *
 * <p>It cannot prove that a real CLI behaves like the fixture driver, nor that a real process group dies on
 * a stop: the driver and the supervisor are both fakes, which is exactly why the assertions above are about
 * order and durable facts rather than about timing.
 */
class RunDispatcherIT {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path projectDirectory;

    /** The upload root a run's files must live under; deliberately not the project directory. */
    @TempDir Path attachmentDirectory;

    private RunJournal journal;
    private TaskRunRepository runs;
    private ProjectRepository projects;
    private DecisionRepository decisions;
    private JdbcRunQueue queue;
    private RunCleanupService cleanup;
    private RunControlGate gate;
    private UUID projectId;
    private UUID conversationId;

    private void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL");
        String user = required("AGENTSMASTER_TEST_JDBC_USER");
        String password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "dispatcher_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        jdbc.execute("create sequence dispatcher_terminal_fail start 100");
        jdbc.execute("""
            create function dispatcher_fail() returns trigger language plpgsql as $$
            begin
              if NEW.state = 'ENDED' and OLD.state <> 'ENDED'
                 and nextval('dispatcher_terminal_fail') = 1 then
                raise exception 'injected terminal failure';
              end if;
              return NEW;
            end $$""");
        jdbc.execute("create trigger dispatcher_fail before update on task_run "
            + "for each row execute function dispatcher_fail()");
        // A second injection point: the native reference write that must happen before any prompt.
        jdbc.execute("create sequence dispatcher_session_fail start 100");
        jdbc.execute("""
            create function dispatcher_session_fail_fn() returns trigger language plpgsql as $$
            begin
              if NEW.native_session_ref is not null and OLD.native_session_ref is null
                 and nextval('dispatcher_session_fail') = 1 then
                raise exception 'injected native session failure';
              end if;
              return NEW;
            end $$""");
        jdbc.execute("create trigger dispatcher_session_fail before update on task_run "
            + "for each row execute function dispatcher_session_fail_fn()");
        // A third injection point: the delivery acknowledgement write, which must never free capacity.
        jdbc.execute("create sequence dispatcher_ack_fail start 100");
        jdbc.execute("""
            create function dispatcher_ack_fail_fn() returns trigger language plpgsql as $$
            begin
              if NEW.delivery_evidence is not null and OLD.delivery_evidence is null
                 and nextval('dispatcher_ack_fail') = 1 then
                raise exception 'injected acknowledgement failure';
              end if;
              return NEW;
            end $$""");
        jdbc.execute("create trigger dispatcher_ack_fail before update on task_run "
            + "for each row execute function dispatcher_ack_fail_fn()");
    }

    @AfterEach
    void cleanup() {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
    }

    @BeforeEach
    void fixture() {
        database();
        jdbc.execute("select setval('dispatcher_terminal_fail', 100, false)");
        jdbc.execute("select setval('dispatcher_session_fail', 100, false)");
        jdbc.execute("select setval('dispatcher_ack_fail', 100, false)");
        journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        runs = new TaskRunRepository(jdbc);
        projects = new ProjectRepository(jdbc);
        decisions = new DecisionRepository(jdbc);
        queue = new JdbcRunQueue(jdbc, runs,
            new TransactionTemplate(new DataSourceTransactionManager(source)));
        gate = new RunControlGate();
        projectId = UUID.randomUUID();
        projects.insert(projectId, "alpha", projectDirectory.toAbsolutePath().toString(), null, "fixture", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "fixture", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    @Test void persistedContainerCodexRestrictedOrUnspecifiedModesAreExplicitlyUnsupportedWithoutLaunch() {
        var provider = new dev.agentsmaster.adapter_codex.CodexProvider(true);
        for (String sandbox : java.util.Arrays.asList(null, "read-only", "workspace-write")) {
            var selection = JSON.createObjectNode().put("providerId", "codex").put("approvalMode", "full-access").put("approvalPolicy", "never");
            if (sandbox == null) selection.putNull("sandbox"); else selection.put("sandbox", sandbox);
            UUID runId = submit(selection.toString());
            var supervisor = new RecordingSupervisor();
            dispatcher(provider, supervisor).run(claim(runId));
            var stored = run(runId);
            assertEquals(RunEndReason.UNSUPPORTED, stored.endReason());
            assertEquals("execution_configuration_not_supported", stored.nativeOutcome());
            assertEquals(selection, stored.frozenSelection());
            assertTrue(supervisor.launches.isEmpty());
            assertTrue(supervisor.stops.isEmpty(), "this exact refusal proves no OS submission");
            assertNotNull(stored.stoppedAt());
        }
    }

    @Test void persistedContainerCodexRequiresExplicitFullAccessProductTokenEvenWithFullNativePair() {
        var provider = new dev.agentsmaster.adapter_codex.CodexProvider(true);
        for (String mode : java.util.Arrays.asList(null, "read-only", "on-request")) {
            var selection = JSON.createObjectNode().put("providerId", "codex")
                .put("approvalPolicy", "never").put("sandbox", "danger-full-access");
            if (mode == null) selection.putNull("approvalMode"); else selection.put("approvalMode", mode);
            UUID runId = submit(selection.toString());
            var supervisor = new RecordingSupervisor();
            dispatcher(provider, supervisor).run(claim(runId));
            var stored = run(runId);
            assertEquals(RunEndReason.UNSUPPORTED, stored.endReason());
            assertEquals("execution_configuration_not_supported", stored.nativeOutcome());
            assertEquals(selection, stored.frozenSelection(), "neither explicit restriction nor native values may be rewritten");
            assertTrue(supervisor.launches.isEmpty());
            assertTrue(supervisor.stops.isEmpty());
            assertNotNull(stored.stoppedAt());
        }
    }

    @Test void aCleanTurnSettlesTheRunWithContiguousEventsAnAckAndOneAnswerableQuestion() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"approvalPolicy\":\"on-request\"}");
        var observedQuestionState = new AtomicReference<String>();
        var driver = new FixtureDriver();
        // The question must be persisted as answerable before the turn ends; settle expires it afterwards.
        driver.beforeTerminal = () -> {
            // A real CLI can only produce a terminal after turn/start was acknowledged, and the workbench
            // records that acknowledgement before the turn runs. Waiting for it here is what makes the
            // "NATIVE_ACK is stored" assertion a fact instead of a race against the executor's settle.
            awaitAcknowledgement(runId);
            observedQuestionState.set(awaitQuestionState(runId));
        };
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor(id -> {
            var stored = runs.find(UUID.fromString(id)).orElseThrow();
            return stored.terminal() && stored.stopped();
        });

        dispatcher(provider, supervisor).run(claim(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertEquals("ok", stored.nativeOutcome());
        assertTrue(stored.output().complete(), "the native terminal and the clean close both arrived");
        assertNotNull(stored.stoppedAt(), "a confirmed stop is recorded as its own fact");

        var revisions = jdbc.queryForList("select revision from event where run_id=? order by revision",
            Long.class, runId);
        assertTrue(revisions.size() >= 4, "turn start, text, question and terminal are all persisted");
        for (int index = 0; index < revisions.size(); index++)
            assertEquals(index + 1L, revisions.get(index), "a committed run owns a gap-free 1..N sequence");
        assertEquals(revisions.size() + 1L, stored.revision(), "the terminal row takes the last revision");

        assertEquals("NATIVE_ACK", jdbc.queryForObject(
            "select delivery_evidence->>'kind' from task_run where run_id=?", String.class, runId));
        assertEquals("turn-1", jdbc.queryForObject(
            "select delivery_evidence->>'reference' from task_run where run_id=?", String.class, runId));

        assertEquals(1, jdbc.queryForObject("select count(*) from decision where run_id=?", Integer.class, runId));
        assertEquals("QUEUED", observedQuestionState.get(),
            "the question is answerable while the turn is live, not only after it ended");
        assertEquals("EXPIRED", jdbc.queryForObject(
            "select delivery_state from decision where run_id=?", String.class, runId),
            "settling the run expires open questions in the same transaction (design §9.5)");

        assertEquals(1, supervisor.launches.size());
        assertEquals(projectDirectory.toAbsolutePath(), supervisor.launches.getFirst().workingDirectory(),
            "the CLI is started in the project's real directory");
        assertEquals(List.of(runId.toString()), supervisor.stops, "the group is stopped after the turn");
        assertFalse(supervisor.releases.isEmpty(), "the per-run record is released at least once");
        assertEquals(List.of(runId.toString()),
            supervisor.releases.stream().distinct().toList(),
            "every release is for this run only");
        assertTrue(supervisor.releaseProof.stream().allMatch(Boolean::booleanValue),
            "each release observed both durable facts (terminal AND stop proof)");
        assertTrue(driver.calls.contains("close"), "the transport is closed before the group is stopped");
        assertTrue(driver.calls.indexOf("initialize") < driver.calls.indexOf("submit"));
    }

    @Test void aRunWithoutAnInstalledProviderIsUnsupportedAndNeverLaunches() {
        var runId = submit("{\"providerId\":\"absent\"}");
        var provider = new FixtureProvider("fixture", new FixtureDriver());
        var supervisor = new RecordingSupervisor();

        dispatcher(provider, supervisor).run(claim(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.UNSUPPORTED, stored.endReason());
        assertEquals("provider_not_installed", stored.nativeOutcome());
        assertTrue(supervisor.launches.isEmpty(), "an uninstalled provider must never reach the supervisor");
        assertEquals(0, provider.driversCreated.get());
    }

    /**
     * S01-U: a run queued before admission froze the native pair kept only the product wire token.
     *
     * <p>Reading such a row as "no choice" is how an explicit {@code read-only} run silently became the
     * CLI's default execution. The dispatch must instead settle it with the reason the user sees and hand
     * the slot back — no supervisor launch, no handshake, no prompt — because a configuration the user did
     * not ask for is worse than a refusal they can retry (D-8). The row is left exactly as it was stored:
     * nothing here rewrites history, and the user's next message is admitted as a fresh selection.
     *
     * <p>The fourth shape is the control: a document that chose nothing has nothing to lose and must still
     * start, or every untouched queued run would be refused by the same check.
     */
    @Test void legacyExplicitQueuedSelectionNeverLaunchesAsDefault() {
        // The rows this test is about were admitted before the execution lock existed. A conversation
        // created now is EDITABLE and freezes its first selection, which is a different rule; marking the
        // fixture LEGACY is what makes the queued documents the pre-upgrade shape this test reads.
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        var dispatcher = dispatcher(provider, supervisor);

        for (String mode : List.of("read-only", "on-request", "full-access")) {
            var legacy = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"approvalMode\":\""
                + mode + "\"}");

            dispatcher.run(claim(legacy));

            var stored = run(legacy);
            assertEquals(TaskRunRepository.ENDED, stored.state(),
                "the pre-upgrade " + mode + " row ends instead of leaving a claimed slot behind");
            assertEquals(RunEndReason.UNSUPPORTED, stored.endReason());
            assertEquals(RunSelection.LEGACY_SELECTION_INCOMPLETE, stored.nativeOutcome(),
                "the failure panel shows this field, so it has to name the remedy");
            assertNotNull(stored.stoppedAt(), "a run that never launched proves it, so its slot is free");
            assertEquals(0, cleanup.pendingCount());
            assertEquals(0, jdbc.queryForObject("select count(*) from event where run_id=?",
                Integer.class, legacy), "a refused selection produces no native event");
            assertNull(jdbc.queryForObject("select delivery_evidence->>'kind' from task_run where run_id=?",
                String.class, legacy), "nothing was ever submitted, so nothing was acknowledged");
        }

        assertTrue(supervisor.launches.isEmpty(),
            "no pre-upgrade explicit selection may reach the supervisor as a default execution");
        assertEquals(0, supervisor.launchAttempts.get());
        assertEquals(0, provider.driversCreated.get(), "no driver was created for a refused selection");
        assertTrue(driver.calls.isEmpty(), "no handshake, no session and no prompt were attempted");

        var nativeDefault = submit("{\"providerId\":\"fixture\",\"model\":null,\"approvalMode\":null,"
            + "\"approvalPolicy\":null,\"sandbox\":null}");

        dispatcher.run(claim(nativeDefault));

        var started = run(nativeDefault);
        assertEquals(RunEndReason.COMPLETED, started.endReason(),
            "a frozen document that chose nothing is executable, not incomplete");
        assertEquals(1, supervisor.launches.size(), "the control shape launches exactly once");
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count());
        assertNull(driver.sessions.getFirst().approvalPolicy(),
            "the native default still reaches the adapter as the absence of a choice");
    }

    @Test void aRunThatLostTheSendIntentIsNeitherLaunchedNorGivenASecondEnding() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(runId);
        assertTrue(runs.requestStop(runId).isPresent(), "the stop request owns the run");
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();

        dispatcher(provider, supervisor).run(claimed);

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state(),
            "the zero-launch proof lets cleanup finish without a supervisor handle");
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertEquals("cancelled_before_launch", stored.nativeOutcome());
        assertNotNull(stored.stoppedAt(), "the gate proved no process was launched, so the stop fact is known");
        assertTrue(supervisor.launches.isEmpty());
        assertTrue(supervisor.stops.isEmpty(), "no supervisor stop is needed after the zero-launch proof");
        assertEquals(0, provider.driversCreated.get());
        assertTrue(driver.calls.isEmpty(), "no handshake, no session and no turn were attempted");
    }

    @Test void launchExceptionRequiresStopProof() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(runId);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        supervisor.launchError = new IllegalStateException("launch failed");
        supervisor.stopOutcome = StopOutcome.unconfirmed("no handle in this JVM");

        dispatcher(provider, supervisor).run(claimed);

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("launch_failed", stored.nativeOutcome());
        assertNull(stored.stoppedAt(), "a launch exception never proves that no process was spawned");
        assertTrue(occupying(), "without a stop proof the run keeps its slot");
        assertEquals(1, cleanup.pendingCount());
        assertEquals(0, provider.driversCreated.get());
        assertEquals(1, supervisor.launchAttempts.get());

        supervisor.stopOutcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        cleanup.retryPending();

        stored = run(runId);
        assertNotNull(stored.stoppedAt());
        assertFalse(occupying(), "a proven stop releases the slot");
        assertEquals(0, cleanup.pendingCount());
    }

    /**
     * RT-02: a claimed run whose program does not exist is the one launch failure that proves no process
     * was handed to the OS, so the run settles and its project slot is released without any supervisor
     * handle. The real {@link LocalProcessSupervisor} is used on purpose: the proof under test is the
     * production resolution, and a fake supervisor could only assert the dispatcher's reaction to it.
     */
    @Test void missingExecutableSettlesAndReleasesClaim() {
        var firstRun = submit("{\"providerId\":\"fixture\"}");
        var secondRun = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(firstRun);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        provider.executable = projectDirectory.resolve("agentsmaster-absent-cli").toAbsolutePath().toString();
        var supervisor = new LocalProcessSupervisor();

        dispatcher(provider, supervisor).run(claimed);

        var stored = run(firstRun);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("launch_failed", stored.nativeOutcome());
        assertNotNull(stored.stoppedAt(),
            "a run that never spawned needs no supervisor stop before the stop fact is durable");
        assertFalse(occupying(), "the zero-spawn proof releases the slot instead of waiting for a handle");
        assertEquals(0, cleanup.pendingCount());
        assertTrue(supervisor.present(firstRun.toString()).isEmpty(), "the supervisor recorded no process");
        assertEquals(0, provider.driversCreated.get(), "no driver was created for a program that is not there");
        assertTrue(driver.calls.isEmpty(), "no handshake, session or prompt reached a native side");
        assertEquals(0, jdbc.queryForObject("select count(*) from event where run_id=?",
            Integer.class, firstRun), "a refused launch produces no native event");
        assertNull(jdbc.queryForObject("select delivery_evidence->>'kind' from task_run where run_id=?",
            String.class, firstRun), "nothing was ever submitted, so nothing was acknowledged");

        var next = queue.claimNext(projectId, 1).orElseThrow();
        assertEquals(secondRun, next.runId(), "the freed slot admits the next queued run");
    }

    /**
     * The mirror case: any other launch failure may have spawned a process. Without a stop proof the row
     * keeps its stop fact empty, its slot occupied and its cleanup entry pending, however often it is
     * retried — "no handle" is never treated as "not running".
     */
    @Test void launchMayHaveSpawnedNeverReleasesWithoutProof() {
        var firstRun = submit("{\"providerId\":\"fixture\"}");
        var secondRun = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(firstRun);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        supervisor.launchError = new java.io.UncheckedIOException(new java.io.IOException("cannot start"));
        supervisor.stopOutcome = StopOutcome.unconfirmed("no handle in this JVM");
        var dispatcher = dispatcher(provider, supervisor);

        dispatcher.run(claimed);
        cleanup.retryPending();
        cleanup.retryPending();

        var stored = run(firstRun);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("launch_failed", stored.nativeOutcome());
        assertNull(stored.stoppedAt(), "an unconfirmed stop is never written as a stop fact");
        assertTrue(occupying(), "a launch that may have spawned keeps its slot");
        assertEquals(1, cleanup.pendingCount(), "the retry interval, not the caller, owns the next stop");
        assertTrue(supervisor.stops.size() >= 2,
            "every retry spends its own stop budget instead of taking an absent handle for a stop");
        assertTrue(queue.claimNext(projectId, 1).isEmpty(), "the next run is not admitted while the slot is held");
        assertEquals(TaskRunRepository.QUEUED, run(secondRun).state());
    }

    @Test void nativeTerminalBeatsLaterDispatchFailure() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(runId);
        var driver = new FixtureDriver();
        driver.submitThrowsAfterTurn = true;
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();

        dispatcher(provider, supervisor).run(claimed);

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.COMPLETED, stored.endReason(),
            "a native terminal observed before the submit failure must not be replaced by UNKNOWN");
        assertEquals("ok", stored.nativeOutcome());
        // close() may seal the queue before the executor drains the terminal/EOF frames, so the output
        // verdict is deliberately not this test's contract. The complete candidate is asserted by
        // driverCloseErrorKeepsTheCompleteSettlementCandidate and the real-PG terminal failure case.
        assertNotNull(stored.stoppedAt(), "cleanup still proves the stop after the native ending");
        assertEquals(0, cleanup.pendingCount());
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count(),
            "the prompt is submitted exactly once");
    }

    @Test void driverCloseErrorKeepsTheCompleteSettlementCandidate() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(runId);
        var driver = new FixtureDriver();
        driver.closeThrows = true;
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        jdbc.execute("select setval('dispatcher_terminal_fail', 1, false)");

        dispatcher(provider, supervisor).run(claimed);

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.COMPLETED, stored.endReason(),
            "the complete R01 candidate survives a failed terminal write and a driver close error");
        assertEquals("ok", stored.nativeOutcome());
        assertTrue(stored.output().complete());
        assertNotNull(stored.stoppedAt());
        assertEquals(0, cleanup.pendingCount());
        assertEquals(List.of(runId.toString()), supervisor.releases.stream().distinct().toList());
    }

    @Test void alreadyQueuedSecondTurnUsesSessionCreatedByFirstTurn() {
        var first = submit("{\"providerId\":\"fixture\"}");
        var second = submit("{\"providerId\":\"fixture\"}");
        var otherConversation = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(otherConversation, projectId, "fixture", "other chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", otherConversation);
        var elsewhere = submit(otherConversation, "{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        driver.sessionId = "s1";
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();

        assertEquals(TaskRunRepository.QUEUED, run(second).state(), "both turns wait before the first opened");
        dispatcher(provider, supervisor).run(claim(first));
        dispatcher(provider, supervisor).run(claim(second));
        dispatcher(provider, supervisor).run(claim(elsewhere));

        assertEquals(3, driver.sessions.size());
        assertFalse(driver.sessions.get(0).resume(), "the first turn of a chat starts a fresh session");
        assertEquals("s1", driver.sessions.get(1).nativeSessionId(),
            "the turn queued before s1 existed still resumes it, because dispatch reads the conversation");
        assertNull(driver.sessions.get(2).nativeSessionId(),
            "another conversation never borrows a session from its neighbour");
        assertEquals("s1", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from conversation where conversation_id=?",
            String.class, conversationId), "the chat keeps the reference the next turn must resume");
        assertEquals("s1", jdbc.queryForObject(
            "select native_session_ref #>> '{}' from task_run where run_id=?", String.class, second),
            "the run records what this turn actually ran against");
    }

    @Test void simultaneousConversationsKeepNativeResumeAndStopOwnershipSeparate() throws Exception {
        UUID other = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(other, projectId, "fixture", "other chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", other);
        String selection = "{\"providerId\":\"fixture\"}";
        UUID firstA = submit(selection);
        UUID nextA = submit(selection);
        UUID firstB = submit(other, selection);
        UUID nextB = submit(other, selection);
        var driverA = new FixtureDriver();
        driverA.sessionId = "session-A";
        driverA.deferTerminal = true;
        var driverB = new FixtureDriver();
        driverB.sessionId = "session-B";
        driverB.deferTerminal = true;
        var live = new LiveDrivers();
        var supervisor = new RecordingSupervisor();
        var sharedCleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate);
        java.util.function.Function<FixtureDriver, RunDispatcher> dispatch = driver -> new RunDispatcher(
            runs, projects, new ConversationRepository(jdbc), journal, decisions,
            new ProviderRegistry(List.of(new FixtureProvider("fixture", driver))), supervisor, live,
            Clock.systemUTC(), gate, sharedCleanup, new AttachmentRepository(jdbc), attachmentDirectory);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            QueueEntry claimA = queue.claimNext(projectId, 4).orElseThrow();
            assertEquals(firstA, claimA.runId());
            var runningA = pool.submit(() -> dispatch.apply(driverA).run(claimA));
            assertTrue(driverA.turnPublished.await(5, TimeUnit.SECONDS));
            var secondClaim = queue.claimNext(projectId, 4);
            assertTrue(secondClaim.isPresent(), "another conversation must be claimable while A is live");
            QueueEntry claimB = secondClaim.orElseThrow();
            assertEquals(firstB, claimB.runId(), "A's followup cannot block the first turn of B");
            var runningB = pool.submit(() -> dispatch.apply(driverB).run(claimB));
            assertTrue(driverB.turnPublished.await(5, TimeUnit.SECONDS));
            awaitAcknowledgement(firstA);
            awaitAcknowledgement(firstB);
            assertFalse(driverA.sessions.getFirst().resume());
            assertFalse(driverB.sessions.getFirst().resume());
            assertEquals(List.of(projectDirectory.toAbsolutePath(), projectDirectory.toAbsolutePath()),
                supervisor.launches.stream().map(LaunchSpec::workingDirectory).toList(),
                "both CLIs use the shared actual project directory");

            var stopOutcome = new RunStopService(runs, live, gate, sharedCleanup).stop(firstA);
            assertTrue(stopOutcome == RunStopService.Outcome.STOPPED
                || stopOutcome == RunStopService.Outcome.UNCONFIRMED,
                "stop may await the executor's terminal report: " + stopOutcome);
            assertTrue(driverA.calls.contains("interrupt"));
            assertFalse(driverB.calls.contains("interrupt"));
            assertFalse(supervisor.stops.contains(firstB.toString()));
            assertEquals(TaskRunRepository.RUNNING, run(firstB).state());
            assertNull(run(firstB).stoppedAt());
            // STOPPING makes the executor yield; a stopped process must not invent a native success.
            // Its report can race the stop response, so inspect final facts after handler cleanup.
            runningA.get(10, TimeUnit.SECONDS);
            sharedCleanup.retryNow(firstA);
            var stoppedA = run(firstA);
            assertEquals(TaskRunRepository.ENDED, stoppedA.state());
            assertNotNull(stoppedA.stoppedAt());
            assertEquals(RunEndReason.CANCELLED, stoppedA.endReason());
            assertFalse(sharedCleanup.isPending(firstA));
            assertEquals(TaskRunRepository.RUNNING, run(firstB).state());
            assertNull(run(firstB).stoppedAt());
            assertFalse(driverB.calls.contains("interrupt"));
            assertFalse(supervisor.stops.contains(firstB.toString()));

            var resumedA = new FixtureDriver();
            resumedA.sessionId = "session-A";
            // The current scan already passed A2 while A1 held the conversation. B2 is still blocked.
            assertEquals(JdbcRunQueue.ClaimStatus.ROUND_COMPLETE, queue.claimNextDetailed(projectId, 4).status());
            QueueEntry claimNextA = queue.claimNext(projectId, 4).orElseThrow();
            assertEquals(nextA, claimNextA.runId());
            dispatch.apply(resumedA).run(claimNextA);
            assertEquals("session-A", resumedA.sessions.getFirst().nativeSessionId());
            assertTrue(resumedA.sessions.getFirst().resume());
            assertTrue(queue.claimNext(projectId, 4).isEmpty(), "B2 still waits for live B1");

            driverB.finishDeferredTurn();
            runningB.get(10, TimeUnit.SECONDS);
            var resumedB = new FixtureDriver();
            resumedB.sessionId = "session-B";
            QueueEntry claimNextB = queue.claimNext(projectId, 4).orElseThrow();
            assertEquals(nextB, claimNextB.runId());
            dispatch.apply(resumedB).run(claimNextB);
            assertEquals("session-B", resumedB.sessions.getFirst().nativeSessionId());
            assertTrue(resumedB.sessions.getFirst().resume());
            assertEquals("session-A", jdbc.queryForObject("select native_session_ref #>> '{}' from task_run where run_id=?", String.class, nextA));
            assertEquals("session-B", jdbc.queryForObject("select native_session_ref #>> '{}' from task_run where run_id=?", String.class, nextB));
        } finally {
            if (driverA.sink != null && !run(firstA).terminal()) driverA.finishDeferredTurn();
            if (driverB.sink != null && !run(firstB).terminal()) driverB.finishDeferredTurn();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test void changedProjectDefaultsDoNotChangeQueuedExecutionSelection() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\"}");
        jdbc.update("update project set default_provider_id='absent', default_model_id='m-2' "
            + "where project_id=?", projectId);
        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor();

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        assertEquals(1, driver.sessions.size());
        assertEquals("m-1", driver.sessions.getFirst().model(),
            "the frozen choice decides, not the default that changed after admission");
        assertEquals(RunEndReason.COMPLETED, run(runId).endReason());
    }

    @Test void changedConversationExecutionDefaultsDoNotChangeQueuedExecutionSelection() {
        // The symmetric half of the project-default invariant: the conversation now offers another model and
        // another effort, and the run that was queued before that keeps exactly what it froze.
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"thoughtLevel\":\"high\"}");
        jdbc.update("update conversation set model_id='m-9', thought_level='enabled' where conversation_id=?",
            conversationId);
        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor();

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        assertEquals(1, driver.sessions.size());
        assertEquals("m-1", driver.sessions.getFirst().model(),
            "dispatch reads the frozen selection, never the conversation's current default");
        assertEquals("high", driver.sessions.getFirst().thoughtLevel());
        assertEquals(RunEndReason.COMPLETED, run(runId).endReason());
    }

    @Test void nativeReferencePersistenceFailureSendsNoPrompt() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        jdbc.execute("select setval('dispatcher_session_fail', 1, false)");
        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor();

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("native_session_unrecorded", stored.nativeOutcome());
        assertEquals(1, driver.sessions.size(), "the session was opened once");
        assertEquals(0, driver.calls.stream().filter("submit"::equals).count(),
            "a reference that could not be saved must never be followed by a prompt");
        assertEquals(0, driver.submittedText.size());
        assertNotNull(stored.stoppedAt(),
            "the fixture supervisor confirms the group gone, so this ending may release the slot");
    }

    @Test void unsupportedNativeReferenceNeverSilentlyStartsFresh() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        jdbc.update("update conversation set native_session_ref=cast(? as jsonb) where conversation_id=?",
            "{\"sessionId\":\"object-shaped\"}", conversationId);
        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor();

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.UNSUPPORTED, stored.endReason());
        assertEquals("native_reference_unsupported", stored.nativeOutcome());
        assertTrue(driver.sessions.isEmpty(), "a reference this layer cannot read is not replaced by a guess");
        assertEquals(0, driver.calls.stream().filter("submit"::equals).count());
    }

    @Test void explicitConfigurationMismatchSendsNoPrompt() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"approvalPolicy\":\"on-request\","
            + "\"sandbox\":\"workspace-write\"}");
        var driver = new FixtureDriver();
        driver.applied = new DriverSession.Applied("m-2", "never", "danger-full-access", true);

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.CONFIG_MISMATCH, stored.endReason());
        assertEquals("config_mismatch", stored.nativeOutcome());
        assertEquals(0, driver.calls.stream().filter("submit"::equals).count(),
            "a configuration the user did not ask for is never used for a prompt");
        assertEquals(1, driver.sessions.size(), "the contradiction is discovered from the session receipt");
    }

    @Test void appliedEvidenceRecordsTheReceiptBesideTheFrozenRequest() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"approvalPolicy\":\"on-request\","
            + "\"thoughtLevel\":\"high\"}");
        var driver = new FixtureDriver();
        driver.applied = new DriverSession.Applied("m-1", "on-request", null, true, "high");

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        assertEquals(RunEndReason.COMPLETED, run(runId).endReason());
        var evidence = jdbc.queryForObject("select applied_selection::text from task_run where run_id=?",
            String.class, runId);
        assertNotNull(evidence, "the receipt is stored beside the request, not instead of it");
        var applied = JSON.readTree(evidence);
        assertEquals("m-1", applied.path("model").asString());
        assertEquals("high", applied.path("thoughtLevel").asString());
        assertTrue(applied.path("observed").asBoolean(), "an observed receipt says so explicitly");
        assertEquals("high", run(runId).frozenSelection().path("thoughtLevel").asString(),
            "the frozen request is unchanged by the evidence");
    }

    @Test void unobservedAppliedConfigurationDoesNotReject() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\",\"approvalPolicy\":\"on-request\"}");
        var driver = new FixtureDriver();

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        assertEquals(RunEndReason.COMPLETED, run(runId).endReason(),
            "an unreported field is not a contradiction");
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count());
    }

    @Test void nativeDefaultDoesNotConflictWithObservedValue() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        driver.applied = new DriverSession.Applied("whatever-the-cli-chose", null, null, true);

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        assertEquals(RunEndReason.COMPLETED, run(runId).endReason(),
            "leaving the model to the CLI cannot conflict with the CLI's own choice");
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count());
    }

    @Test void frozenTemplateExtraReachesBothRequestBoundariesVerbatim() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"hy4-preview\","
            + "\"approvalPolicy\":\"default\",\"extra\":{\"readOnly\":\"true\"}}");
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);

        dispatcher(provider, new RecordingSupervisor()).run(claim(runId));

        assertEquals(Map.of("readOnly", "true"), provider.launchRequest.extra(),
            "the launch receives the frozen template values");
        assertEquals("hy4-preview", provider.launchRequest.model());
        assertEquals("default", provider.launchRequest.approvalPolicy());
        assertEquals(Map.of("readOnly", "true"), driver.sessions.getFirst().extra(),
            "the session receives the same map without the runner reading a vendor key");
        assertEquals("default", driver.sessions.getFirst().approvalPolicy());
        assertEquals("hy4-preview", driver.sessions.getFirst().model());
    }

    @Test void explicitTemplateModeContradictionStillSendsNoPrompt() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"hy4-preview\","
            + "\"approvalPolicy\":\"default\",\"extra\":{\"readOnly\":\"true\"}}");
        var driver = new FixtureDriver();
        driver.applied = new DriverSession.Applied("hy4-preview", "fullAccess", null, true);

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        assertEquals(RunEndReason.CONFIG_MISMATCH, run(runId).endReason());
        assertEquals("config_mismatch", run(runId).nativeOutcome());
        assertEquals(0, driver.calls.stream().filter("submit"::equals).count(),
            "the dispatcher refuses before any prompt when the receipt contradicts the frozen mode");
    }

    @Test void refusedEvidenceSettlesAndStopsWithoutWaitingForStreamClose() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        driver.evidence = DeliveryEvidence.refused("policy refused the turn");
        driver.deferTerminal = true;

        var startedAt = System.nanoTime();
        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));
        var elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

        var stored = run(runId);
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("native_refused", stored.nativeOutcome());
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count(), "a refusal is never re-sent");
        assertTrue(elapsed.compareTo(Duration.ofSeconds(20)) < 0,
            "a turned-down prompt must not wait for a stream that will never close");
        assertEquals("REFUSED", jdbc.queryForObject(
            "select delivery_evidence->>'kind' from task_run where run_id=?", String.class, runId));
    }

    @Test void unknownEvidenceSettlesOnceAndNeverResends() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        driver.evidence = DeliveryEvidence.unknown("the write expired");
        driver.deferTerminal = true;

        dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));

        var stored = run(runId);
        assertEquals(RunEndReason.UNKNOWN, stored.endReason());
        assertEquals("native_send_unknown", stored.nativeOutcome());
        assertEquals(1, driver.calls.stream().filter("submit"::equals).count(),
            "an unknown delivery is settled once and never retried automatically");
        assertEquals(0, cleanup.pendingCount(), "the ending and the stop fact are both durable");
    }

    @Test void writtenEvidenceStillWaitsForNativeTerminal() throws Exception {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        driver.evidence = DeliveryEvidence.written("corr-1");
        driver.deferTerminal = true;
        var finished = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var worker = Thread.ofVirtual().start(() -> {
            try {
                dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor()).run(claim(runId));
            } catch (Throwable failure) {
                finished.set(failure);
            }
        });

        assertTrue(driver.turnPublished.await(10, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertEquals(TaskRunRepository.RUNNING, run(runId).state(),
            "a written receipt proves delivery, not the end of the turn");
        driver.finishDeferredTurn();
        worker.join(Duration.ofSeconds(20));

        assertNull(finished.get(), "the dispatch finished without an error");
        assertEquals(RunEndReason.COMPLETED, run(runId).endReason());
        assertEquals("WRITTEN", jdbc.queryForObject(
            "select delivery_evidence->>'kind' from task_run where run_id=?", String.class, runId),
            "written evidence is recorded as written, never promoted to a native acknowledgement");
    }

    @Test void stopDuringSessionOpenPreventsPromptSubmission() throws Exception {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var driver = new FixtureDriver();
        var gateToSession = new java.util.concurrent.CountDownLatch(1);
        driver.sessionGate = gateToSession;
        var dispatcher = dispatcher(new FixtureProvider("fixture", driver), new RecordingSupervisor());
        var finished = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var worker = Thread.ofVirtual().start(() -> {
            try {
                dispatcher.run(claim(runId));
            } catch (Throwable failure) {
                finished.set(failure);
            }
        });
        while (driver.sessions.isEmpty()) Thread.sleep(10);

        var stop = new RunStopService(runs, new LiveDrivers(), gate, cleanup);
        assertEquals(RunStopService.Outcome.STOPPED, stop.stop(runId));
        gateToSession.countDown();
        worker.join(Duration.ofSeconds(20));

        assertNull(finished.get());
        assertEquals(0, driver.calls.stream().filter("submit"::equals).count(),
            "a stop that wins during the handshake keeps the prompt out of the native stream");
        assertEquals(RunEndReason.CANCELLED, run(runId).endReason());
    }

    @Test void ackWriteFailureCannotReleaseCapacity() {
        var runId = submit("{\"providerId\":\"fixture\"}");
        jdbc.execute("select setval('dispatcher_ack_fail', 1, false)");
        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor();
        supervisor.stopOutcome = StopOutcome.unconfirmed("the group may still be alive");

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        assertEquals(1, driver.calls.stream().filter("submit"::equals).count());
        assertTrue(occupying(),
            "an unconfirmed stop keeps the slot even when the ending is already durable");
        assertEquals(1, cleanup.pendingCount(), "the scanner keeps retrying the stop proof");
    }

    @Test void aHealthyRunningRunIsNotStoppedByTheScanner() throws Exception {
        var runId = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(runId);
        var driver = new FixtureDriver();
        driver.deferTerminal = true;
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        var dispatcher = dispatcher(provider, supervisor);

        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> turn = pool.submit(() -> {
                dispatcher.run(claimed);
                return null;
            });
            assertTrue(driver.turnPublished.await(5, TimeUnit.SECONDS), "the turn is in flight");

            assertEquals(0, cleanup.pendingCount(), "a live turn is not a cleanup target");
            cleanup.retryPending();
            assertTrue(supervisor.stops.isEmpty(), "the scanner must not stop a healthy RUNNING run");

            driver.finishDeferredTurn();
            turn.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        var stored = run(runId);
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertEquals(0, cleanup.pendingCount());
    }

    @Test void stopBeforeLaunchPreventsLateSpawnAndFreesCapacity() {
        var firstRun = submit("{\"providerId\":\"fixture\"}");
        var secondRun = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(firstRun);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        supervisor.stopOutcome = StopOutcome.unconfirmed("no handle in this JVM");
        var dispatcher = dispatcher(provider, supervisor);
        var stopService = new RunStopService(runs, new LiveDrivers(), gate, cleanup);

        assertEquals(RunStopService.Outcome.UNCONFIRMED, stopService.stop(firstRun));
        assertEquals(1, cleanup.pendingCount());

        dispatcher.run(claimed);

        var stored = run(firstRun);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertNotNull(stored.stoppedAt(), "the gate proved no process was launched, so the fact is durable");
        assertEquals(0, cleanup.pendingCount());
        assertTrue(supervisor.launches.isEmpty(), "stop won the gate; no process was spawned");
        assertEquals(0, provider.driversCreated.get());
        assertEquals(1, supervisor.stops.size(), "only the stop request's own attempt was needed");

        var next = queue.claimNext(projectId, 1).orElseThrow();
        assertEquals(secondRun, next.runId(), "the freed slot admits the next queued run");
    }

    @Test void stopInFlightWhileDispatchRunsPreventsTheLateSpawn() throws Exception {
        var firstRun = submit("{\"providerId\":\"fixture\"}");
        var secondRun = submit("{\"providerId\":\"fixture\"}");
        var claimed = claim(firstRun);
        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor();
        supervisor.stopOutcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        supervisor.stopEntered = new java.util.concurrent.CountDownLatch(1);
        supervisor.releaseStop = new java.util.concurrent.CountDownLatch(1);
        var dispatcher = dispatcher(provider, supervisor);
        var stopService = new RunStopService(runs, new LiveDrivers(), gate, cleanup);

        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<RunStopService.Outcome> stop =
                pool.submit(() -> stopService.stop(firstRun));
            assertTrue(supervisor.stopEntered.await(5, TimeUnit.SECONDS),
                "the stop request is committed and the supervisor budget is in flight");

            // The dispatcher runs on its own worker while the stop is still inside its supervisor call;
            // the main thread must stay free to release the latch in finally if anything blocks.
            java.util.concurrent.Future<?> dispatch = pool.submit(() -> {
                dispatcher.run(claimed);
                return null;
            });
            dispatch.get(10, TimeUnit.SECONDS);
            supervisor.releaseStop.countDown();
            assertEquals(RunStopService.Outcome.STOPPED, stop.get(10, TimeUnit.SECONDS));
        } finally {
            supervisor.releaseStop.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        var stored = run(firstRun);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.CANCELLED, stored.endReason());
        assertNotNull(stored.stoppedAt());
        assertEquals(0, cleanup.pendingCount());
        assertTrue(supervisor.launches.isEmpty(), "the gate saw STOPPING and spawned nothing");
        assertEquals(0, provider.driversCreated.get());

        var next = queue.claimNext(projectId, 1).orElseThrow();
        assertEquals(secondRun, next.runId(), "the freed slot admits the next queued run");
    }

    /**
     * A run's bound files reach the driver, in the order the user attached them.
     *
     * <p>This is the join the unit tests cannot make: the rows are written by the admission path, read back
     * by {@code RunAttachments}, and handed to the driver as {@code TurnAttachment}s. A break anywhere in
     * that chain would show up as a text-only turn, which is exactly the silent downgrade the design
     * forbids.
     */
    @Test void aBoundFileReachesTheDriverInOrder() throws Exception {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\"}");
        Path image = Files.write(attachmentDirectory.resolve("shot.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G'});
        Path notes = Files.writeString(attachmentDirectory.resolve("notes.md"), "hello", StandardCharsets.UTF_8);
        attach(runId, 1, "shot.png", "image", "image/png", image);
        attach(runId, 2, "notes.md", "file", "text/markdown", notes);

        var driver = new FixtureDriver();
        var supervisor = new RecordingSupervisor(id -> {
            var stored = runs.find(UUID.fromString(id)).orElseThrow();
            return stored.terminal() && stored.stopped();
        });

        dispatcher(new FixtureProvider("fixture", driver), supervisor).run(claim(runId));

        assertEquals(1, driver.intents.size(), "the driver was given exactly one turn");
        var sent = driver.intents.getFirst();
        assertEquals("do the thing", sent.text(), "the admitted text is unchanged by carrying files");
        assertEquals(2, sent.attachments().size(), "both bound files travelled with the turn");
        assertEquals("shot.png", sent.attachments().getFirst().fileName());
        assertEquals(TurnAttachment.Kind.IMAGE, sent.attachments().getFirst().kind());
        assertEquals(image.toAbsolutePath().normalize().toString(),
            sent.attachments().getFirst().controlledPath(), "the path is the server's, not the client's");
        assertEquals("notes.md", sent.attachments().get(1).fileName());
        assertEquals(TurnAttachment.Kind.FILE, sent.attachments().get(1).kind());
        assertEquals(RunEndReason.COMPLETED, run(runId).endReason());
    }

    /**
     * A file that vanished between admission and dispatch refuses the turn instead of sending the text.
     *
     * <p>The refusal must happen before the gate opens: a launched CLI would have to be stopped again for a
     * message that can never be correct.
     */
    @Test void aMissingAttachmentFileRefusesBeforeLaunch() {
        var runId = submit("{\"providerId\":\"fixture\",\"model\":\"m-1\"}");
        attach(runId, 1, "gone.txt", "file", "text/plain",
            attachmentDirectory.resolve("never-written.txt"));

        var driver = new FixtureDriver();
        var provider = new FixtureProvider("fixture", driver);
        var supervisor = new RecordingSupervisor(id -> true);

        dispatcher(provider, supervisor).run(claim(runId));

        var stored = run(runId);
        assertEquals(TaskRunRepository.ENDED, stored.state());
        assertEquals(RunEndReason.FAILED, stored.endReason());
        assertEquals("attachment_missing", stored.nativeOutcome(),
            "the ending names the file fact instead of a generic dispatch failure");
        assertTrue(supervisor.launches.isEmpty(), "no process may start for an unreadable file");
        assertTrue(driver.intents.isEmpty(), "nothing was submitted");
        assertEquals(0, provider.driversCreated.get(), "no transport was created either");
    }

    /**
     * Writes the upload row an admitted message would have written, plus the run's reference to it.
     *
     * <p>The size and digest are taken from the file that exists, so a test that wants a mismatch writes
     * the mismatch itself; a file that does not exist is stored with its intended size and no digest.
     */
    private void attach(UUID runId, int ordinal, String fileName, String kind, String mime, Path file) {
        long size;
        String sha256;
        try {
            byte[] bytes = Files.readAllBytes(file);
            size = bytes.length;
            sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception missing) {
            size = 5;
            sha256 = null;
        }
        UUID uploadId = UUID.randomUUID();
        jdbc.update("""
            insert into attachment_upload(upload_id,conversation_id,actor_id,file_name,mime,kind,size_bytes,
                sha256,storage_key,status,idempotency_key,bound_run_id,expires_at)
            values (?,?,?,?,?,?,?,?,?,'READY',?,?, now() + interval '1 day')""",
            uploadId, conversationId, UUID.randomUUID().toString(), fileName, mime, kind, size,
            sha256 == null ? "0".repeat(64) : sha256, file.toString(), "upload-" + uploadId, runId);
        jdbc.update("""
            insert into attachment(attachment_id,run_id,ordinal,upload_id,storage_key,file_name,mime,size_bytes)
            values (?,?,?,?,?,?,?,?)""",
            UUID.randomUUID(), runId, ordinal, uploadId, file.toString(), fileName, mime, size);
    }

    /** The FIFO head has to be claimed before it can be dispatched: beginSend no longer promotes QUEUED. */
    private QueueEntry claim(UUID runId) {
        var run = run(runId);
        return queue.claimNext(run.projectId(), 1)
            .orElseThrow(() -> new AssertionError("run " + runId + " was not claimable"));
    }

    private RunDispatcher dispatcher(Provider provider, ProcessSupervisor supervisor) {
        cleanup = new RunCleanupService(RunCleanupService.Store.of(runs, journal), supervisor, gate);
        return new RunDispatcher(runs, projects, new ConversationRepository(jdbc), journal, decisions,
            new ProviderRegistry(List.of(provider)), supervisor, new LiveDrivers(), Clock.systemUTC(), gate,
            cleanup, new AttachmentRepository(jdbc), attachmentDirectory);
    }

    private boolean occupying() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from task_run where started_at is not null "
                + "and (state <> 'ENDED' or stopped_at is null))", Boolean.class));
    }

    private UUID submit(String frozenSelection) {
        return submit(conversationId, frozenSelection);
    }

    private UUID submit(UUID conversation, String frozenSelection) {
        return new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversation, "do the thing", JSON.readTree(frozenSelection),
            "key-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID()).runId();
    }

    private TaskRunRepository.TaskRun run(UUID runId) {
        var found = runs.find(runId);
        assertTrue(found.isPresent());
        return found.get();
    }

    /**
     * Waits until the persisted question exists and reports its delivery state.
     *
     * <p>Runs inside the fixture driver, between the decision signal and the terminal: after the terminal
     * these rows are expired by design, so this is the only moment the answerable state can be observed.
     */
    /** Waits until the dispatch acknowledgement is durable; the turn's ending cannot precede it. */
    private void awaitAcknowledgement(UUID runId) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            var kinds = jdbc.queryForList("select delivery_evidence->>'kind' from task_run where run_id=?",
                String.class, runId);
            if (!kinds.isEmpty() && kinds.getFirst() != null) return;
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for the dispatch acknowledgement");
            }
        }
        fail("the dispatch acknowledgement was never persisted");
    }

    private String awaitQuestionState(UUID runId) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            var states = jdbc.queryForList("select delivery_state from decision where run_id=?", String.class, runId);
            if (!states.isEmpty()) return states.getFirst();
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    /** Records what the supervisor was asked to do; a launch is accepted without starting anything. */
    private static final class RecordingSupervisor implements ProcessSupervisor {
        private final List<LaunchSpec> launches = new CopyOnWriteArrayList<>();
        private final List<String> stops = new CopyOnWriteArrayList<>();
        private final List<String> releases = new CopyOnWriteArrayList<>();
        private final List<Boolean> releaseProof = new CopyOnWriteArrayList<>();
        private final java.util.function.Predicate<String> releaseProofPolicy;
        private volatile StopOutcome stopOutcome = StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);
        volatile RuntimeException launchError;
        final AtomicInteger launchAttempts = new AtomicInteger();
        volatile java.util.concurrent.CountDownLatch stopEntered;
        volatile java.util.concurrent.CountDownLatch releaseStop;

        RecordingSupervisor() {
            this(id -> true);
        }

        RecordingSupervisor(java.util.function.Predicate<String> releaseProofPolicy) {
            this.releaseProofPolicy = releaseProofPolicy;
        }

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            launchAttempts.incrementAndGet();
            if (launchError != null) throw launchError;
            launches.add(spec);
            return new RunHandle(runId, ProcessSupervisor.unitName(runId), Instant.now(), null);
        }

        @Override public StopOutcome stop(String runId) {
            stops.add(runId);
            var entered = stopEntered;
            if (entered != null) entered.countDown();
            var release = releaseStop;
            if (release != null) {
                try {
                    if (!release.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("test did not release the stop budget");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted inside the stop budget", interrupted);
                }
            }
            return stopOutcome;
        }

        @Override public void release(String runId) {
            releases.add(runId);
            releaseProof.add(releaseProofPolicy.test(runId));
        }

        @Override public EndFacts endFacts(String runId) { return EndFacts.unknown(); }

        @Override public RuntimeIo io(String runId) {
            return new RuntimeIo() {
                @Override public OutputStream stdin() { return new ByteArrayOutputStream(); }
                @Override public InputStream stdout() { return new ByteArrayInputStream(new byte[0]); }
                @Override public InputStream stderr() { return new ByteArrayInputStream(new byte[0]); }
            };
        }
    }

    /** One installed provider whose launch is a real {@link LaunchSpec} over the test directory. */
    private static final class FixtureProvider implements Provider {
        private final String providerId;
        private final FixtureDriver driver;
        private final AtomicInteger driversCreated = new AtomicInteger();
        /** What the launch asks the OS to run; a test can point it at a program that does not exist. */
        private volatile String executable = "fixture-cli";
        volatile LaunchRequest launchRequest;

        FixtureProvider(String providerId, FixtureDriver driver) {
            this.providerId = providerId;
            this.driver = driver;
        }

        @Override public ProviderDescriptor descriptor() {
            // The fixture speaks the pinned one-shot template, which is what lets it declare a mode at all:
            // a mode without a template that can express it is rejected at registration.
            return new ProviderDescriptor(providerId, "Fixture", "fixture", "fixture-cli",
                List.of("on-request"), ExecutionPolicyMappings.CODEX_TEMPLATE, Map.of(), "2026-10-31");
        }

        @Override public LaunchSpec launchSpec(LaunchRequest request) {
            this.launchRequest = request;
            return new LaunchSpec(executable, List.of("--agent"), request.workingDirectory(), Map.of(),
                Duration.ofSeconds(5));
        }

        @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
            driversCreated.incrementAndGet();
            driver.sink = sink;
            return driver;
        }
    }

    /**
     * A driver that answers the protocol without a process: the handshake succeeds, the session opens and
     * one turn is published as the four signals plus the stream's end.
     */
    private static class FixtureDriver implements AgentDriver {
        private final List<String> calls = new CopyOnWriteArrayList<>();
        private final List<String> submittedText = new CopyOnWriteArrayList<>();
        /** Every turn the dispatcher actually handed over, so its text and files are both assertable. */
        private final List<TurnIntent> intents = new CopyOnWriteArrayList<>();
        private final List<SessionRequest> sessions = new CopyOnWriteArrayList<>();
        volatile String sessionId = "native-session";
        volatile DeliveryEvidence evidence = DeliveryEvidence.nativeAck("turn-1");
        volatile DriverSession.Applied applied = DriverSession.Applied.UNOBSERVED;
        volatile java.util.concurrent.CountDownLatch sessionGate;
        final java.util.concurrent.CountDownLatch turnPublished = new java.util.concurrent.CountDownLatch(1);
        private AgentSignalSink sink;
        private volatile Runnable beforeTerminal = () -> { };
        volatile boolean deferTerminal;
        volatile boolean submitThrowsAfterTurn;
        volatile boolean closeThrows;

        @Override public CompletionStage<DriverHandshake> initialize() {
            calls.add("initialize");
            return CompletableFuture.completedFuture(
                new DriverHandshake("fixture", "1", "fixture-cli 1.0", List.of("m-1"), "m-1"));
        }

        @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
            calls.add("openSession");
            sessions.add(request);
            var gate = sessionGate;
            if (gate != null) {
                try {
                    if (!gate.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("the test never released the session handshake");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted during the session handshake", interrupted);
                }
            }
            return CompletableFuture.completedFuture(new DriverSession(sessionId, applied));
        }

        @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
            calls.add("submit");
            submittedText.add(intent.text());
            intents.add(intent);
            publishOpening();
            turnPublished.countDown();
            if (!deferTerminal) {
                if (submitThrowsAfterTurn) {
                    publishEnding();
                    throw new IllegalStateException("receipt lost after the turn");
                }
                // A real CLI ends its turn out of band, never inline with the caller's submit: publishing it
                // here would let the ending race the acknowledgement write that the protocol orders before it.
                Thread.ofVirtual().start(this::publishEnding);
            }
            return CompletableFuture.completedFuture(evidence);
        }

        void finishDeferredTurn() {
            publishEnding();
        }

        @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
            throw new UnsupportedOperationException("the fixture asks no answerable question");
        }

        @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
            throw new UnsupportedOperationException("the fixture rejects nothing");
        }

        @Override public CompletionStage<InterruptResult> interrupt() {
            calls.add("interrupt");
            return CompletableFuture.completedFuture(InterruptResult.requested("fixture"));
        }

        @Override public void close() {
            calls.add("close");
            if (closeThrows) throw new AssertionError("fixture close failed");
        }

        private void publishOpening() {
            publish(AgentSignalType.TURN_STARTED,
                JSON.createObjectNode().put("nativeTurnId", "turn-1").put("source", "fixture"));

            var first = JSON.createObjectNode().put("text", "hello ").put("messageId", "m1").put("stream", "answer");
            publish(AgentSignalType.TEXT_DELTA, first);
            var second = JSON.createObjectNode().put("text", "world").put("messageId", "m1").put("stream", "answer");
            publish(AgentSignalType.TEXT_DELTA, second);

            var question = JSON.createObjectNode();
            question.put("kind", "approval");
            question.put("question", "Allow the command?");
            question.put("nativeRef", 7);
            question.set("options", JSON.createArrayNode().add(JSON.createObjectNode().put("optionId", "allow-once")));
            publish(AgentSignalType.DECISION_REQUEST, question);
        }

        private void publishEnding() {
            beforeTerminal.run();
            publish(AgentSignalType.TURN_COMPLETED,
                JSON.createObjectNode().put("nativeTurnId", "turn-1").put("detail", "ok"));
            sink.accept(DriverSignal.closed(EofState.CLEAN));
        }

        private void publish(AgentSignalType type, JsonNode payload) {
            sink.accept(DriverSignal.of(new AgentSignal(type, SignalOwner.DRIVER, Instant.now(), payload)));
        }
    }
}
