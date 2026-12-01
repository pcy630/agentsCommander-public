package dev.agentsmaster.runner.exec;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import static org.junit.jupiter.api.Assertions.*;

/**
 * The shared pipeline against the real schema (T1.6). Three things can only be proven here:
 *
 * <ul>
 *   <li>a clean turn leaves a contiguous {@code 1..N} revision sequence and exactly one terminal row;</li>
 *   <li>a ten-megabyte flood still settles: the terminal decides the outcome, and the three output facts
 *       satisfy {@code task_run_gap_source} instead of being rejected by it;</li>
 *   <li>a batch that committed but was reported as failed is replayed without a duplicate row or a
 *       second revision, which is what makes the writer's retry safe.</li>
 * </ul>
 */
class TaskExecutorIT {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String schema;
    private DriverManagerDataSource source;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant WHEN = Instant.parse("2026-10-21T03:00:00Z");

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
        schema = "executor_" + UUID.randomUUID().toString().replace("-", "");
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
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        journal = new RunJournal(jdbc, transactions);
        runs = new TaskRunRepository(jdbc);
        projectId = UUID.randomUUID();
        new ProjectRepository(jdbc).insert(projectId, "alpha", "/srv/alpha", null, "codex", null);
        conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "alpha chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required for ITs");
        return value;
    }

    private UUID submit() {
        return new OrdinaryRunFixture(jdbc).reserve(journal, projectId, conversationId, "do the thing", JSON.createObjectNode(),
            "key-" + UUID.randomUUID(), "agentsmaster-run-" + UUID.randomUUID()).runId();
    }

    private TaskExecutor executor(UUID runId, EventBatchWriter.Sink sink, long byteBudget) {
        return new TaskExecutor(runId, new ExecutorFixture.Policy(), new JournalRunPort(runs, journal, runId, Clock.systemUTC()),
            sink, Clock.systemUTC(), byteBudget, Duration.ofSeconds(5), Duration.ofMillis(500));
    }

    private static boolean settled(TaskExecutor executor) throws Exception {
        try {
            return executor.settled().toCompletableFuture().get(30, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            fail("the executor never settled");
            return false;
        }
    }

    private TaskRunRepository.TaskRun run(UUID runId) {
        var run = runs.find(runId);
        assertTrue(run.isPresent());
        return run.get();
    }

    @Test void aCleanTurnLeavesContiguousRevisionsAndOneTerminalRow() throws Exception {
        var runId = submit();
        var executor = executor(runId, (batch) -> journal.append(runId, batch), NativeFrameQueue.MAX_UNWRITTEN_BYTES);
        executor.start();
        executor.accept(ExecutorFixture.delta("m1", "hello "));
        executor.accept(ExecutorFixture.delta("m1", "world"));
        executor.accept(ExecutorFixture.terminal());
        executor.accept(ExecutorFixture.closed(EofState.CLEAN));
        assertTrue(settled(executor), "a clean turn is a complete output");

        var stored = run(runId);
        assertEquals(RunEndReason.COMPLETED, stored.endReason());
        assertEquals("SUCCEEDED", stored.nativeOutcome());
        assertTrue(stored.output().complete());
        assertFalse(stored.output().truncated());
        assertEquals(0, stored.output().droppedFrames());
        assertEquals(3, stored.revision(), "two events own 1..2 and the terminal row occupies the last number");
        var revisions = jdbc.queryForList("select revision from event where run_id=? order by revision",
            Long.class, runId);
        assertEquals(List.of(1L, 2L), revisions, "a committed run owns a gap-free sequence");
        assertEquals(1, jdbc.queryForObject("select count(*) from task_run where run_id=? and state='ENDED'",
            Integer.class, runId));
    }

    @Test void aTenMegabyteFloodSettlesWithTheTerminalAndARecordedGap() throws Exception {
        var runId = submit();
        var gate = new CountDownLatch(1);
        var entering = new CountDownLatch(1);
        var executor = executor(runId, batch -> {
            entering.countDown();
            try {
                if (!gate.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("test never released the writer");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return journal.append(runId, batch);
        }, NativeFrameQueue.MAX_UNWRITTEN_BYTES);
        try {
            executor.start();
            // The writer must be blocked before the flood starts. Whatever it already polled no longer counts
            // against the queue budget, so without this barrier the first poll can take up to 64 frames and
            // the old 400-frame flood fits under 10 MiB without a single refusal.
            executor.accept(ExecutorFixture.delta("m1", "primer"));
            assertTrue(entering.await(10, TimeUnit.SECONDS), "the writer is blocked before the flood starts");
            String chunk = "x".repeat(29_000);
            // 600 frames is 17,406,600 bytes: past the 10 MiB budget even if another 64 frames were already
            // in the writer. The unit test uses the same scale.
            for (int i = 0; i < 600; i++) executor.accept(ExecutorFixture.bulk(chunk));
            assertTrue(executor.counters().dropped() > 0,
                "the flood must refuse frames before the writer is released, or this test proves no gap");
            executor.accept(ExecutorFixture.terminal());
            executor.accept(ExecutorFixture.closed(EofState.CLEAN));
            gate.countDown();
            assertFalse(settled(executor), "a flood past the budget is a gap, never a complete output");

            var stored = run(runId);
            assertEquals(RunEndReason.COMPLETED, stored.endReason(), "the native terminal still decides the outcome");
            assertTrue(stored.output().truncated(), "the gate truncated the output");
            assertTrue(stored.output().droppedFrames() > 0);
            assertFalse(stored.output().complete());
            var revisions = jdbc.queryForList("select revision from event where run_id=? order by revision",
                Long.class, runId);
            assertEquals(revisions.size(), revisions.stream().distinct().count(), "no revision was written twice");
            assertEquals(revisions.size(), jdbc.queryForObject("select count(*) from event where run_id=?", Integer.class, runId));
        } finally {
            gate.countDown();
            executor.close();
        }
    }

    @Test void aCommittedButReportedFailedBatchReplaysWithoutASecondRowOrRevision() throws Exception {
        var runId = submit();
        var firstCommit = new AtomicInteger();
        var executor = executor(runId, batch -> {
            int inserted = journal.append(runId, batch);
            // The commit succeeded; the caller sees a connection failure, so the writer retries the batch.
            if (firstCommit.getAndIncrement() == 0) throw new IllegalStateException("connection reset after commit");
            return inserted;
        }, NativeFrameQueue.MAX_UNWRITTEN_BYTES);
        executor.start();
        executor.accept(ExecutorFixture.delta("m1", "once"));
        executor.accept(ExecutorFixture.terminal());
        executor.accept(ExecutorFixture.closed(EofState.CLEAN));
        assertTrue(settled(executor));
        assertEquals(2, jdbc.queryForObject("select count(*) from event where run_id=?", Integer.class, runId),
            "the replayed batch added no second row");
        assertEquals(3, run(runId).revision(), "and no second revision");
    }

    @Test void aRunStoppedBeforeTheExecutorStartsIsNotOverwritten() throws Exception {
        var runId = submit();
        runs.markStarted(runId);
        runs.markStopping(runId);
        var executor = executor(runId, batch -> journal.append(runId, batch), NativeFrameQueue.MAX_UNWRITTEN_BYTES);
        executor.start();
        executor.accept(ExecutorFixture.delta("m1", "late"));
        var thrown = assertThrows(ExecutionException.class, () -> settled(executor),
            "a STOPPING row is not a persisted terminal, so the executor cannot complete normally");
        assertInstanceOf(SettlementFailed.class, thrown.getCause());
        var stored = run(runId);
        assertEquals(TaskRunRepository.STOPPING, stored.state(), "the stop path keeps ownership of the ending");
        assertNull(stored.endReason());
        assertEquals(0, jdbc.queryForObject("select count(*) from event where run_id=?", Integer.class, runId),
            "a stopped run wrote no late event");
    }

    /**
     * The real lock proof: a second connection holds the run row while the terminal transaction is
     * waiting. close() must not answer for that transaction, an outside reader must still see the old
     * facts, and only releasing the lock may commit the ending.
     */
    @Test void closeDuringBlockedSettlementWaitsForTheCommittedTerminal() throws Exception {
        UUID runId = submit();
        // The claim is explicit since R02: beginSend only confirms an already started run.
        assertTrue(runs.markStarted(runId));
        assertTrue(journal.beginSend(runId));
        UUID decisionId = UUID.randomUUID();
        new dev.agentsmaster.persistence.DecisionRepository(jdbc).insert(decisionId, runId,
            JSON.createObjectNode().put("id", "q1"), "question", "Proceed?", JSON.createArrayNode(), null);

        var terminalWritten = new CountDownLatch(1);
        var lockHeld = new CountDownLatch(1);
        var executor = executor(runId, batch -> {
            int written = journal.append(runId, batch);
            if (batch.stream().anyMatch(draft -> draft.type().equals("task.state"))) {
                terminalWritten.countDown();
                try {
                    if (!lockHeld.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("the test never acquired the row lock");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            return written;
        }, NativeFrameQueue.MAX_UNWRITTEN_BYTES);

        var lock = source.getConnection();
        lock.setAutoCommit(false);
        try {
            int lockPid;
            try (var statement = lock.createStatement();
                 var rows = statement.executeQuery("select pg_backend_pid()")) {
                assertTrue(rows.next());
                lockPid = rows.getInt(1);
            }
            executor.start();
            executor.accept(ExecutorFixture.delta("m1", "hello"));
            executor.accept(ExecutorFixture.terminal());
            executor.accept(ExecutorFixture.closed(EofState.CLEAN));
            assertTrue(terminalWritten.await(10, TimeUnit.SECONDS), "the terminal event committed");
            try (var statement = lock.prepareStatement("select run_id from task_run where run_id=? for update")) {
                statement.setObject(1, runId);
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next(), "the run row exists to lock");
                }
            }
            lockHeld.countDown();
            awaitBlockedSettlement(lockPid);

            executor.close();
            var future = executor.settled().toCompletableFuture();
            assertFalse(future.isDone() && !future.isCompletedExceptionally(),
                "close must not complete normally while the terminal transaction is blocked");

            var before = run(runId);
            assertEquals(TaskRunRepository.RUNNING, before.state(), "the committed terminal is not visible yet");
            assertNull(before.endReason());
            var beforeOutput = before.output();
            assertEquals(EofState.UNKNOWN, beforeOutput.eof(), "no integrity has been committed yet");
            assertFalse(beforeOutput.truncated());
            assertEquals(0, beforeOutput.droppedFrames());
            assertTrue(beforeOutput.complete());
            long beforeRevision = before.revision();
            assertEquals(0, jdbc.queryForObject(
                "select count(*) from message where run_id=? and role='agent'", Integer.class, runId),
                "the reply must not be projected before the terminal commits");
            assertEquals("QUEUED", jdbc.queryForObject(
                "select delivery_state from decision where decision_id=?", String.class, decisionId),
                "the decision is still open while the terminal transaction is blocked");

            lock.rollback();

            boolean committed;
            try {
                committed = future.get(30, TimeUnit.SECONDS);
            } catch (ExecutionException failed) {
                // The close interrupt may abort the JDBC socket. That is an honest failed settlement, not a
                // finished run: the intent keeps the native terminal and the database keeps every old fact.
                var settlement = assertInstanceOf(SettlementFailed.class, failed.getCause());
                assertEquals(RunEndReason.COMPLETED, settlement.intent().reason());
                assertEquals("SUCCEEDED", settlement.intent().nativeOutcome());
                assertEquals(EofState.CLEAN, settlement.intent().output().eof());
                assertTrue(settlement.intent().output().complete());
                assertFalse(settlement.intent().output().truncated());

                var unchanged = run(runId);
                assertEquals(before.state(), unchanged.state(), "the aborted terminal changed no state");
                assertNull(unchanged.endReason(), "the aborted terminal wrote no end reason");
                assertEquals(beforeRevision, unchanged.revision(), "the aborted terminal wrote no revision");
                assertEquals(beforeOutput, unchanged.output(), "the aborted terminal wrote no integrity");
                assertEquals("QUEUED", jdbc.queryForObject(
                    "select delivery_state from decision where decision_id=?", String.class, decisionId),
                    "the aborted terminal expired no decision");
                assertEquals(0, jdbc.queryForObject(
                    "select count(*) from message where run_id=? and role='agent'", Integer.class, runId),
                    "the aborted terminal projected no reply");
                return;
            }
            assertTrue(committed, "a completed settlement means the clean output was committed");

            var after = run(runId);
            assertEquals(TaskRunRepository.ENDED, after.state());
            assertEquals(RunEndReason.COMPLETED, after.endReason());
            assertEquals(beforeRevision + 1, after.revision(), "the terminal occupies exactly one revision");
            assertTrue(after.output().complete());
            assertEquals(EofState.CLEAN, after.output().eof());
            assertEquals("EXPIRED", jdbc.queryForObject(
                "select delivery_state from decision where decision_id=?", String.class, decisionId));
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from message where run_id=? and role='agent'", Integer.class, runId));
            assertEquals("hello", jdbc.queryForObject(
                "select body from message where run_id=? and role='agent'", String.class, runId));
        } finally {
            lockHeld.countDown();
            try { lock.rollback(); } catch (RuntimeException ignored) { }
            lock.close();
            executor.close();
        }
    }

    /**
     * Bounded observation that this test's settlement UPDATE is queued behind the lock session. The
     * blocker is identified by PID, so an unrelated update in a shared database can never satisfy it.
     */
    private void awaitBlockedSettlement(int lockPid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                select count(*) from pg_stat_activity
                where datname=current_database() and wait_event_type='Lock'
                  and query ilike '%update task_run%'
                  and ? = any(pg_blocking_pids(pid))""", Integer.class, lockPid);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(20);
        }
        fail("the settlement update never blocked on the row lock held by pid " + lockPid);
    }

    /** The smallest provider-shaped policy: protocol knowledge only. */
    static final class ExecutorFixture {
        private static RawAgentEvent frame(String type, tools.jackson.databind.node.ObjectNode payload) {
            return new RawAgentEvent(UUID.randomUUID(), 1, "native", "turn", type, WHEN, payload);
        }
        static RawAgentEvent delta(String message, String text) {
            return frame("delta", JSON.createObjectNode().put("messageId", message).put("text", text));
        }
        static RawAgentEvent bulk(String text) {
            return frame("item/completed", JSON.createObjectNode().put("text", text));
        }
        static RawAgentEvent terminal() {
            return frame("turn/completed", JSON.createObjectNode().put("status", "completed"));
        }
        static RawAgentEvent closed(EofState eof) {
            return frame("runtime.closed", JSON.createObjectNode().put("eofState", eof.name()));
        }

        static final class Policy implements TaskExecutor.Policy {
            public boolean accept(RawAgentEvent frame) { return true; }
            public boolean terminal(RawAgentEvent frame) { return frame.sourceType().equals("turn/completed"); }
            public boolean endOfStream(RawAgentEvent frame) { return frame.sourceType().equals("runtime.closed"); }
            public boolean decision(RawAgentEvent frame) { return frame.payload().has("id"); }
            public RawAgentEvent merge(RawAgentEvent tail, RawAgentEvent incoming) {
                if (!tail.sourceType().equals("delta") || !incoming.sourceType().equals("delta")) return null;
                if (!Objects.equals(tail.payload().path("messageId").asString(null),
                    incoming.payload().path("messageId").asString(null))) return null;
                var payload = (tools.jackson.databind.node.ObjectNode) tail.payload().deepCopy();
                payload.put("text", tail.payload().path("text").asString("") + incoming.payload().path("text").asString(""));
                return new RawAgentEvent(tail.runtimeId(), tail.epoch(), tail.nativeSessionId(), tail.nativeTurnId(),
                    tail.sourceType(), tail.occurredAt(), payload);
            }
            public Optional<RunJournal.EventDraft> normalize(RawAgentEvent frame) {
                if (frame.sourceType().equals("delta") || frame.sourceType().equals("item/completed"))
                    return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(), "output.delta", frame.occurredAt(),
                        JSON.createObjectNode().put("text", frame.payload().path("text").asString(""))));
                if (frame.sourceType().equals("turn/completed"))
                    return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(), "task.state", frame.occurredAt(),
                        JSON.createObjectNode().put("state", "SUCCEEDED")));
                return Optional.empty();
            }
            public Optional<RunEndReason> endReason(RawAgentEvent frame) { return Optional.of(RunEndReason.COMPLETED); }
            public String nativeOutcome(RawAgentEvent frame) { return "SUCCEEDED"; }
            public EofState eofState(RawAgentEvent frame) { return EofState.parse(frame.payload().path("eofState").asString(null)); }
        }
    }
}
