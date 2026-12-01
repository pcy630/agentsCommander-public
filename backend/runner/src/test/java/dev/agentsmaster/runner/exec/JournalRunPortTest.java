package dev.agentsmaster.runner.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.run.RunControlGate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The two rules this port owns, without a database.
 *
 * <p>An unreadable row answers one question only: "can the run be judged yet?" — it must never be
 * turned into "the run ended elsewhere", because that classification ends a healthy turn as lost
 * output. And a terminal write must not hide a durable stop intent behind a bare {@code UNKNOWN}:
 * a force-killed transport reports the same unknown ending whether or not the user cancelled the run.
 */
class JournalRunPortTest {

    private static final UUID RUN = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PROJECT = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa");
    private static final UUID CONVERSATION = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");
    private static final Instant STARTED = Instant.parse("2026-10-26T00:00:00Z");
    private static final Instant REQUESTED = Instant.parse("2026-10-26T00:00:30Z");
    private static final Instant STOPPED = Instant.parse("2026-10-26T00:00:31Z");
    private static final TaskRunRepository.OutputIntegrity INTEGRITY =
        new TaskRunRepository.OutputIntegrity(false, EofState.CLEAN, 0, true);

    private final MutableClock clock = new MutableClock();
    private final FakeFacts facts = new FakeFacts();

    // ---- defect 1: a read failure is not an ending ------------------------------------------------

    @Test void anUnreadableRowKeepsTheRunActive() {
        facts.readFailure = new IllegalStateException("HikariPool-1 not available, request timed out");

        assertTrue(port().active(),
            "a database that cannot answer is not a report that this run ended somewhere else");
    }

    @Test void aRecoveredReadDecidesAgain() {
        var port = port();
        facts.readFailure = new IllegalStateException("connection refused");
        assertTrue(port.active(), "the outage itself ends nothing");

        facts.readFailure = null;
        facts.row = run(TaskRunRepository.RUNNING, null, null);
        clock.advance(JournalRunPort.STATE_TTL.plusMillis(1));
        assertTrue(port.active(), "the recovered row is still RUNNING, so the turn continues");

        facts.row = run(TaskRunRepository.ENDED, null, STOPPED);
        clock.advance(JournalRunPort.STATE_TTL.plusMillis(1));
        assertFalse(port.active(), "a committed terminal is the only fact that ends the pipeline");
    }

    @Test void anUnreadableRowDoesNotEndThePipeline() throws Exception {
        facts.readFailure = new IllegalStateException("connection refused");
        var executor = new TaskExecutor(RUN, new NoSignals(), port(), batch -> batch.size(), clock);
        executor.start();
        try {
            assertTrue(facts.firstRead.await(5, TimeUnit.SECONDS), "the executor polled the run row");
            assertFalse(settledWithin(executor, Duration.ofMillis(300)),
                "the pipeline keeps running and holds the run while its row cannot be read");
        } finally {
            executor.close();
        }
    }

    // ---- defect 3: a durable stop intent outranks a bare UNKNOWN ----------------------------------

    @Test void aRegisteredStopIntentOutranksABareUnknownTerminal() {
        facts.row = run(TaskRunRepository.STOPPING, REQUESTED, null);

        assertTrue(port().settle(RunEndReason.UNKNOWN, null, INTEGRITY).isPresent(),
            "the ending is still written; only its reason is corrected");
        assertEquals(RunEndReason.CANCELLED, facts.lastReason(),
            "the user cancelled this run, so a force-killed stream must not present itself as unknown");
    }

    @Test void processStopWithoutUserRequestDoesNotInventCancellation() {
        facts.row = run(TaskRunRepository.RUNNING, null, STOPPED);

        port().settle(RunEndReason.UNKNOWN, "stream ended", INTEGRITY);

        assertEquals(RunEndReason.UNKNOWN, facts.lastReason(),
            "a process stop proof is not a user cancellation request");
        assertEquals("stream ended", facts.lastOutcome(), "the native words are evidence and stay as they are");
    }

    @Test void anUnknownWithoutAStopFactStaysUnknown() {
        facts.row = run(TaskRunRepository.RUNNING, null, null);

        port().settle(RunEndReason.UNKNOWN, null, INTEGRITY);

        assertEquals(RunEndReason.UNKNOWN, facts.lastReason(),
            "UNKNOWN is corrected only by a stop fact, never by being unknown");
    }

    @Test void aKnownOutcomeIsNeverRewrittenByAStopIntent() {
        facts.row = run(TaskRunRepository.STOPPING, REQUESTED, null);

        port().settle(RunEndReason.COMPLETED, "SUCCEEDED", INTEGRITY);

        assertEquals(RunEndReason.COMPLETED, facts.lastReason(),
            "a real outcome is not a cancellation merely because a stop was requested");
    }

    @Test void observedNativeUnknownIsNeverRewrittenByAStopIntent() {
        facts.row = run(TaskRunRepository.STOPPING, REQUESTED, null);
        port().settle(RunEndReason.UNKNOWN, null, INTEGRITY, true);
        assertEquals(RunEndReason.UNKNOWN, facts.lastReason());
        assertEquals(INTEGRITY, facts.integrity.getFirst());
    }

    @Test void anUnreadableRowCannotInventAStop() {
        facts.readFailure = new IllegalStateException("connection refused");

        port().settle(RunEndReason.UNKNOWN, null, INTEGRITY);

        assertEquals(RunEndReason.UNKNOWN, facts.lastReason(),
            "an unreadable row proves no stop intent, so the candidate reason is left alone");
        assertEquals(INTEGRITY, facts.integrity.getFirst(), "the output facts are never touched by the rule");
    }

    // ---- fixtures ---------------------------------------------------------------------------------

    private JournalRunPort port() {
        return new JournalRunPort(facts, RUN, clock, new RunControlGate(), DecisionRecorder.NONE, null);
    }

    /** True when the pipeline reached a verdict inside the window; false is "it is still running". */
    private static boolean settledWithin(TaskExecutor executor, Duration window) throws InterruptedException {
        var settled = executor.settled().toCompletableFuture();
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            if (settled.isDone()) return true;
            Thread.sleep(10);
        }
        return settled.isDone();
    }

    private static TaskRunRepository.TaskRun run(String state, Instant stopRequestedAt, Instant stoppedAt) {
        return new TaskRunRepository.TaskRun(RUN, PROJECT, CONVERSATION, 1, "idem", "do", null, state,
            state.equals(TaskRunRepository.ENDED) ? RunEndReason.UNKNOWN : null, null,
            "agentsmaster-run-" + RUN, 0, TaskRunRepository.OutputIntegrity.CLEAN, STARTED, stopRequestedAt,
            stoppedAt, null);
    }

    /** A clock the test moves instead of waiting out the port's quarter-second cache. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-26T00:01:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void advance(Duration elapsed) { now = now.plus(elapsed); }
    }

    /** The port's two durable operations; a read failure is modelled, never swallowed by the fixture. */
    private static final class FakeFacts implements JournalRunPort.Facts {
        /** Dropped by the first read, so "the pipeline is still running" is asserted after a real poll. */
        final CountDownLatch firstRead = new CountDownLatch(1);
        volatile RuntimeException readFailure;
        volatile TaskRunRepository.TaskRun row;
        final List<RunEndReason> reasons = new ArrayList<>();
        final List<String> outcomes = new ArrayList<>();
        final List<TaskRunRepository.OutputIntegrity> integrity = new ArrayList<>();

        @Override public Optional<TaskRunRepository.TaskRun> find(UUID runId) {
            firstRead.countDown();
            var failure = readFailure;
            if (failure != null) throw failure;
            return Optional.ofNullable(row);
        }

        @Override public synchronized OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome,
                                                          TaskRunRepository.OutputIntegrity output) {
            reasons.add(reason);
            outcomes.add(nativeOutcome);
            integrity.add(output);
            return OptionalLong.of(7);
        }

        synchronized RunEndReason lastReason() { return reasons.getLast(); }

        synchronized String lastOutcome() { return outcomes.getLast(); }
    }

    /** No frame is ever accepted here: this fixture is about the poll, not about the protocol. */
    private static final class NoSignals implements TaskExecutor.Policy {
        @Override public boolean accept(RawAgentEvent frame) { return true; }
        @Override public boolean terminal(RawAgentEvent frame) { return false; }
        @Override public boolean endOfStream(RawAgentEvent frame) { return false; }
        @Override public boolean decision(RawAgentEvent frame) { return false; }
        @Override public RawAgentEvent merge(RawAgentEvent tail, RawAgentEvent incoming) { return null; }
        @Override public Optional<RunJournal.EventDraft> normalize(RawAgentEvent frame) { return Optional.empty(); }
        @Override public Optional<RunEndReason> endReason(RawAgentEvent frame) { return Optional.empty(); }
    }
}
