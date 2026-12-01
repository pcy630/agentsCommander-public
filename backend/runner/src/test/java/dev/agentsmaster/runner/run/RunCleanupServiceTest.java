package dev.agentsmaster.runner.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runner.exec.SettlementFailed;
import dev.agentsmaster.runner.exec.TaskExecutor;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The retry contract of the cleanup service, without a database: a pass may only release a run after it
 * has read both committed facts back, every failure keeps the entry, and a known outcome is never
 * replaced by a later UNKNOWN.
 */
class RunCleanupServiceTest {

    private static final UUID RUN = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID PROJECT = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID CONVERSATION = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    private static final TaskRunRepository.OutputIntegrity INTEGRITY =
        new TaskRunRepository.OutputIntegrity(false, EofState.CLEAN, 0, true);

    private FakeStore store;
    private FakeSupervisor supervisor;
    private RunControlGate gate;
    private final AtomicInteger wakes = new AtomicInteger();
    private RunCleanupService cleanup;

    @BeforeEach
    void fixture() {
        store = new FakeStore();
        supervisor = new FakeSupervisor();
        gate = new RunControlGate();
        cleanup = new RunCleanupService(store, supervisor, gate, wakes::incrementAndGet);
    }

    @Test void claimedNeverLaunchedRequiresPositiveDurableTombstone() {
        var allowed = new java.util.concurrent.atomic.AtomicBoolean();
        var calls = new AtomicInteger();
        cleanup = new RunCleanupService(store, supervisor, gate, wakes::incrementAndGet, id -> {
            assertEquals(RUN, id); calls.incrementAndGet(); return allowed.get();
        });
        cleanup.finish(RUN, unknown(), ProcessKnowledge.NEVER_LAUNCHED);
        assertTrue(cleanup.isPending(RUN));
        assertFalse(store.stopped);
        assertTrue(supervisor.releases.isEmpty());
        allowed.set(true);
        cleanup.retryPending();
        assertTrue(store.stopped);
        assertFalse(cleanup.isPending(RUN));
        assertEquals(2, calls.get());
    }

    @Test
    void knownTerminalIntentIsNotDowngradedToUnknown() {
        store.failSettle = 1;
        cleanup.finish(RUN, completed("native_done"), ProcessKnowledge.MUST_PROVE_STOP);
        assertTrue(cleanup.isPending(RUN), "a failed terminal write keeps the run");
        assertFalse(store.terminal);

        // A later stale registration carries only the generic fallback; the known reason must survive.
        cleanup.finish(RUN, unknown(), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryPending();

        assertEquals(List.of(RunEndReason.COMPLETED), store.settledReasons());
        assertEquals("native_done", store.settled.getFirst().nativeOutcome());
        assertFalse(cleanup.isPending(RUN));
        assertEquals(1, wakes.get());
    }

    @Test
    void oldRetryCannotRemoveConcurrentStopIntent() {
        store.afterSettle = () -> cleanup.register(RUN,
            new SettlementIntent(RunEndReason.CANCELLED, "stop_confirmed", null),
            ProcessKnowledge.MUST_PROVE_STOP);

        // The dispatcher registered no outcome; the fallback is committed. During that write a stop
        // registers its stronger intent. The old attempt must not remove what it did not observe.
        cleanup.finish(RUN, null, ProcessKnowledge.NEVER_LAUNCHED);

        assertTrue(cleanup.isPending(RUN),
            "the stale attempt saw the pre-stop entry, so its conditional remove must fail");
        assertTrue(store.terminal, "the fallback terminal itself was committed once");
        assertEquals(List.of(RunEndReason.UNKNOWN), store.settledReasons());

        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN), "the current entry is completed only after both facts read back");
        assertEquals(1, wakes.get());
    }

    @Test
    void stopIntentRegisteredWhileTheStopBudgetRunsIsNotLost() throws Exception {
        var stopEntered = new CountDownLatch(1);
        var releaseStop = new CountDownLatch(1);
        supervisor.stopEntered = stopEntered;
        supervisor.releaseStop = releaseStop;

        var pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> oldRetry = pool.submit(() -> {
                cleanup.finish(RUN, unknown(), ProcessKnowledge.MUST_PROVE_STOP);
                return null;
            });
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS), "the old retry holds the supervisor budget");

            // The gate is free while the supervisor runs: a concurrent stop registers a stronger intent.
            cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
            releaseStop.countDown();
            oldRetry.get(10, TimeUnit.SECONDS);
        } finally {
            releaseStop.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons(),
            "exactly one ending is committed and it is the stop intent registered during the stop");
        assertFalse(cleanup.isPending(RUN));
        assertEquals(1, wakes.get());
    }

    @Test
    void queuedCancelIsRemovedOnlyAfterTheEndingCommits() {
        store.started = false;
        store.failSettle = 1;
        cleanup.finish(RUN, cancelled("cancelled_before_start"), ProcessKnowledge.NEVER_LAUNCHED);

        assertTrue(cleanup.isPending(RUN), "a queued, unsettled run is not done even though it holds no slot");
        assertFalse(store.terminal);

        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN));
        assertTrue(store.terminal);
        assertFalse(store.stopped, "a run that never had a process has no stop fact to write");
        assertEquals(0, supervisor.stops.size());
    }

    @Test
    void genericUnknownDoesNotSwallowLaterDetailedUnknown() {
        cleanup.register(RUN, unknown(), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, new SettlementIntent(RunEndReason.UNKNOWN, "native_send_unknown", INTEGRITY),
            ProcessKnowledge.MUST_PROVE_STOP);

        cleanup.retryPending();

        assertEquals("native_send_unknown", store.settled.getFirst().nativeOutcome());
        assertEquals(INTEGRITY, store.settled.getFirst().output(),
            "the later intent carries the complete native candidate and must not be replaced by the bare one");
    }

    @Test
    void stopIntentDoesNotSwallowLaterFullSettlementCandidate() {
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, new SettlementIntent(RunEndReason.COMPLETED, "native_done", INTEGRITY),
            ProcessKnowledge.MUST_PROVE_STOP);

        cleanup.retryPending();

        assertEquals(RunEndReason.COMPLETED, store.settled.getFirst().reason());
        assertEquals("native_done", store.settled.getFirst().nativeOutcome());
        assertEquals(INTEGRITY, store.settled.getFirst().output(),
            "a bare stop intent must not hide R01's complete settlement candidate");
    }

    @Test
    void confirmedCancellationOutranksUnobservedUnknownButKeepsOutput() {
        cleanup.awaitExecutor(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.executorSettled(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY));
        assertEquals(RunEndReason.CANCELLED, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void laterStopIntentAlsoRetainsTheUnobservedUnknownsIntegrity() {
        cleanup.awaitExecutor(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.executorSettled(RUN, null);
        assertEquals(RunEndReason.CANCELLED, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void earlierFullCandidateIsNotDowngradedByLaterBareIntent() {
        cleanup.register(RUN, new SettlementIntent(RunEndReason.UNKNOWN, "native_timeout", INTEGRITY, true),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);

        cleanup.retryPending();

        assertEquals(RunEndReason.UNKNOWN, store.settled.getFirst().reason());
        assertEquals("native_timeout", store.settled.getFirst().nativeOutcome());
        assertEquals(INTEGRITY, store.settled.getFirst().output(),
            "a later bare stop registration keeps the complete candidate that was already known");
    }

    @Test
    void nativeUnknownTerminalWithNoDetailOutranksStopIntent() {
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY, true),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryPending();
        assertEquals(RunEndReason.UNKNOWN, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void nativeUnknownTerminalStillWinsAfterStopAndUnobservedOutputWereMerged() {
        cleanup.awaitExecutor(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.register(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.executorSettled(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY, true));
        assertEquals(RunEndReason.UNKNOWN, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void awaitingExecutorDoesNotSettleBeforeTheCallback() {
        cleanup.awaitExecutor(RUN, completed("dispatcher_candidate"), ProcessKnowledge.MUST_PROVE_STOP);

        cleanup.retryPending();
        assertTrue(cleanup.isPending(RUN), "the scanner keeps the entry while the executor decides");
        assertEquals(1, supervisor.stops.size(), "the process is still stopped while waiting");
        assertTrue(store.stopped, "a proven stop may be recorded before the terminal is known");
        assertTrue(store.settled.isEmpty(), "no generic terminal is written ahead of the executor");

        cleanup.executorSettled(RUN, new SettlementIntent(RunEndReason.COMPLETED, "native_done", INTEGRITY));

        assertFalse(cleanup.isPending(RUN));
        assertEquals(RunEndReason.COMPLETED, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void liveExecutorPreservesAnObservedNativeTerminalAcrossAConcurrentStop() throws Exception {
        cleanup.executorStarted(RUN);
        assertEquals(0, cleanup.pendingCount(), "an ordinary running executor must not trigger cleanup");
        var terminalObserved = new CountDownLatch(1);
        var allowReport = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var executor = pool.submit(() -> {
                terminalObserved.countDown();
                if (!allowReport.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("not released");
                cleanup.executorSettled(RUN, new SettlementIntent(RunEndReason.COMPLETED, "native_done", INTEGRITY, true));
                return null;
            });
            assertTrue(terminalObserved.await(10, TimeUnit.SECONDS));
            cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
            assertTrue(store.stopped, "stop proof may commit without guessing a terminal");
            assertTrue(store.settled.isEmpty(), "do not settle cancellation before the executor reports");
            allowReport.countDown();
            executor.get(10, TimeUnit.SECONDS);
        }
        assertEquals(RunEndReason.COMPLETED, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void liveExecutorWithoutNativeTerminalEventuallySettlesAsCancelled() {
        cleanup.executorStarted(RUN);
        cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        assertTrue(store.settled.isEmpty());
        cleanup.executorSettled(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY));
        assertEquals(RunEndReason.CANCELLED, store.settled.getFirst().reason());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void waitingForExecutorIsBoundedAndKeepsUnconfirmedState() {
        cleanup.executorStarted(RUN);
        cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        assertFalse(cleanup.waitForExecutor(RUN, java.time.Duration.ofMillis(5)));
        assertTrue(cleanup.isPending(RUN));
        assertTrue(store.settled.isEmpty());
        cleanup.executorCompletedIfLive(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY));
        assertEquals(RunEndReason.CANCELLED, store.settled.getFirst().reason());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void uncertainCommitIsReadBackAndNeverOverwritesExistingTerminal() {
        cleanup.executorStarted(RUN);
        var committed = new SettlementIntent(RunEndReason.COMPLETED, "native_done", INTEGRITY, true);
        store.settle(RUN, committed); // the response to this committed write is lost
        cleanup.executorCompletedIfLive(RUN, new SettlementIntent(RunEndReason.UNKNOWN, null, INTEGRITY));
        assertEquals(List.of(RunEndReason.COMPLETED), store.settledReasons());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
        assertTrue(store.stopped, "the separate stop proof still has to be recorded");
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void nativeFrameAcceptedBeforeStopSurvivesDelayedExecutorReport() throws Exception {
        var json = JsonMapper.builder().build();
        var inWrite = new CountDownLatch(1);
        var callbackDone = new CountDownLatch(1);
        var releaseWrite = new CountDownLatch(1);
        var active = new AtomicBoolean(true);
        TaskExecutor.Policy policy = new TaskExecutor.Policy() {
            public boolean accept(RawAgentEvent event) { return true; }
            public boolean terminal(RawAgentEvent event) { return true; }
            public boolean endOfStream(RawAgentEvent event) { return false; }
            public boolean decision(RawAgentEvent event) { return false; }
            public RawAgentEvent merge(RawAgentEvent a, RawAgentEvent b) { return null; }
            public Optional<RunJournal.EventDraft> normalize(RawAgentEvent event) {
                return Optional.of(new RunJournal.EventDraft(UUID.randomUUID(), "task.state", Instant.now(), json.createObjectNode()));
            }
            public Optional<RunEndReason> endReason(RawAgentEvent event) { return Optional.of(RunEndReason.COMPLETED); }
            public String nativeOutcome(RawAgentEvent event) { return "native_done"; }
        };
        TaskExecutor.RunPort port = new TaskExecutor.RunPort() {
            public boolean active() { return active.get(); }
            public Optional<PersistedEnd> persistedEnd() {
                return Optional.of(new PersistedEnd(TaskRunRepository.STOPPING, false, false));
            }
            public OptionalLong settle(RunEndReason reason, String outcome, TaskRunRepository.OutputIntegrity output) {
                throw new AssertionError("a stopping executor must yield to cleanup");
            }
        };
        var executor = new TaskExecutor(RUN, policy, port, batch -> {
            inWrite.countDown();
            try {
                if (!releaseWrite.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("not released");
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            return batch.size();
        }, java.time.Clock.systemUTC());
        cleanup.executorStarted(RUN);
        executor.settled().whenComplete((value, error) -> {
            try {
                Throwable cause = error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
                cleanup.executorCompletedIfLive(RUN, cause instanceof SettlementFailed failed ? failed.intent() : null);
            } finally {
                callbackDone.countDown();
            }
        });
        executor.start();
        try {
            executor.accept(new RawAgentEvent(UUID.randomUUID(), 1, "session", "turn", "native-terminal",
                Instant.now(), json.createObjectNode()));
            assertTrue(inWrite.await(10, TimeUnit.SECONDS), "the native terminal has been observed before stop");
            cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
            assertTrue(store.stopped);
            assertTrue(store.settled.isEmpty(), "the stop must wait for observed native facts");
            active.set(false);
        } finally {
            releaseWrite.countDown();
        }
        assertThrows(java.util.concurrent.ExecutionException.class,
            () -> executor.settled().toCompletableFuture().get(10, TimeUnit.SECONDS));
        // A dependent CompletableFuture action is not guaranteed to run before a waiter sees completion.
        // Wait for the callback itself, then exercise the retry path from a deterministic point.
        assertTrue(callbackDone.await(10, TimeUnit.SECONDS), "the executor completion callback has run");
        // The completion callback has now registered the verdict and settled the run, so the wait has
        // nothing left to report; the retry is what the stop path would do next.
        cleanup.retryNow(RUN);
        assertEquals(RunEndReason.COMPLETED, store.settled.getFirst().reason());
        assertEquals("native_done", store.settled.getFirst().nativeOutcome());
        assertNotNull(store.settled.getFirst().output());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void provenNeverLaunchOverridesConservativeStopKnowledge() {
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);

        cleanupGate().withRun(RUN, () -> {
            cleanup.proveNeverLaunched(RUN, cancelled("cancelled_before_launch"));
            return null;
        });

        supervisor.outcome = StopOutcome.unconfirmed("the supervisor has no handle");
        cleanup.retryPending();

        assertFalse(cleanup.isPending(RUN));
        assertEquals(0, supervisor.stops.size(),
            "the same-gate zero-launch proof replaces the stop path's provisional requirement");
        assertTrue(store.stopped);
        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
    }

    @Test
    void laterConservativeRegistrationCannotUndoTheZeroLaunchProof() {
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        store.failRecordStopped = 1;
        cleanupGate().withRun(RUN, () -> {
            cleanup.proveNeverLaunched(RUN, cancelled("cancelled_before_launch"));
            return null;
        });
        cleanup.finish(RUN, cancelled("cancelled_before_launch"), ProcessKnowledge.NEVER_LAUNCHED);
        assertTrue(cleanup.isPending(RUN), "the failed stop-fact write keeps the proof pending");

        // A late conservative registration must not resurrect the supervisor requirement while pending.
        cleanup.register(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        supervisor.outcome = StopOutcome.unconfirmed("no handle");

        cleanup.retryPending();

        assertFalse(cleanup.isPending(RUN));
        assertEquals(0, supervisor.stops.size());
        assertTrue(store.stopped);
        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
    }

    @Test
    void proveNeverLaunchedRequiresTheRunGate() {
        assertThrows(IllegalStateException.class,
            () -> cleanup.proveNeverLaunched(RUN, cancelled("cancelled_before_launch")));
    }

    private RunControlGate cleanupGate() {
        return gate;
    }

    @Test
    void unconfirmedStopKeepsPendingAndRetriesWithoutLosingTheIntent() {
        supervisor.outcome = StopOutcome.unconfirmed("still alive");
        cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(RUN));
        assertEquals(1, supervisor.stops.size());
        assertFalse(store.stopped, "an unconfirmed stop may not write the stop fact");
        assertTrue(store.settled.isEmpty());

        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        cleanup.retryPending();

        assertFalse(cleanup.isPending(RUN));
        assertTrue(store.stopped);
        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
        assertEquals(2, supervisor.stops.size());
        assertEquals(1, wakes.get());
    }

    @Test
    void nullIntentFallsBackOnlyWhileTheRunIsStillUnsettled() {
        cleanup.finish(RUN, null, ProcessKnowledge.NEVER_LAUNCHED);

        assertEquals(List.of(RunEndReason.UNKNOWN), store.settledReasons());
        assertEquals("dispatch_failed", store.settled.getFirst().nativeOutcome());
        assertFalse(cleanup.isPending(RUN));
        assertEquals(0, supervisor.stops.size(), "a never-launched run has nothing to stop");
    }

    @Test
    void missingRowKeepsThePendingEntryInsteadOfReleasingIt() {
        store.missing = true;
        cleanup.finish(RUN, completed("ok"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(RUN), "a missing row proves neither fact");
        assertEquals(0, supervisor.releases.size());
        assertEquals(0, wakes.get());
    }

    @Test
    void unreadableRowKeepsThePendingEntry() {
        store.readFails = 1;
        cleanup.finish(RUN, completed("ok"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(RUN));
        assertEquals(0, supervisor.releases.size());

        store.terminal = true;
        store.endReason = RunEndReason.COMPLETED;
        store.stopped = true;
        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void stopFactWriteFailureKeepsPendingUntilRetry() {
        store.failRecordStopped = 1;
        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.TERMINATE);
        cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(RUN));
        assertFalse(store.stopped);
        assertTrue(store.settled.isEmpty());

        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN));
        assertTrue(store.stopped);
        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
    }

    @Test
    void terminalWriteFailureKeepsPendingUntilRetry() {
        store.failSettle = 1;
        cleanup.finish(RUN, completed("native_done"), ProcessKnowledge.MUST_PROVE_STOP);

        assertTrue(cleanup.isPending(RUN));
        assertTrue(store.stopped, "the stop proof is durable even when the ending is not");
        assertFalse(store.terminal);

        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN));
        assertEquals(List.of(RunEndReason.COMPLETED), store.settledReasons());
    }

    @Test
    void releaseFailureKeepsPendingUntilTheNextPass() {
        store.terminal = true;
        store.endReason = RunEndReason.COMPLETED;
        store.stopped = true;
        supervisor.failRelease = 1;
        cleanup.finish(RUN, null, ProcessKnowledge.NEVER_LAUNCHED);

        assertTrue(cleanup.isPending(RUN), "an unreleased handle is not a completed cleanup");
        assertEquals(0, wakes.get());

        cleanup.retryPending();
        assertFalse(cleanup.isPending(RUN));
        assertEquals(1, wakes.get());
        assertEquals(2, supervisor.releases.size());
    }

    /**
     * R03: the startup sweep registers every leftover run before it stops anything, so a run whose stop
     * cannot be proven stays on this list with the ending the sweep would have written — not a generic
     * {@code dispatch_failed} that would rewrite the story of a restart.
     */
    @Test
    void startupRegistrationWaitsForTheStopProofAndKeepsTheStartupEnding() {
        supervisor.outcome = StopOutcome.unconfirmed("the old unit still answers active");
        cleanup.registerStartup(new StartupReaper.StartedRun(RUN, false, false));

        cleanup.retryPending();

        assertTrue(cleanup.isPending(RUN), "an unproven process keeps the run registered");
        assertFalse(store.stopped, "the stop fact needs a proof, not a request");
        assertTrue(store.settled.isEmpty());

        supervisor.outcome = StopOutcome.stopped(StopOutcome.Method.SYSTEMD_STOP);
        cleanup.retryPending();

        assertFalse(cleanup.isPending(RUN));
        assertEquals(List.of(RunEndReason.INTERRUPTED), store.settledReasons());
        assertEquals("interrupted_at_startup", store.settled.getFirst().nativeOutcome());
        assertTrue(store.stopped);
    }

    @Test
    void startupRegistrationOfATerminalRunOnlyFillsTheStopFact() {
        store.terminal = true;
        store.endReason = RunEndReason.COMPLETED;
        cleanup.registerStartup(new StartupReaper.StartedRun(RUN, true, false));

        cleanup.retryPending();

        assertFalse(cleanup.isPending(RUN));
        assertTrue(store.stopped);
        assertTrue(store.settled.isEmpty(), "an ending that already exists is never re-decided");
    }

    @Test
    void neverLaunchedRunRecordsTheStopFactWithoutCallingTheSupervisor() {        cleanup.finish(RUN, new SettlementIntent(RunEndReason.FAILED, "launch_failed", null),
            ProcessKnowledge.NEVER_LAUNCHED);

        assertFalse(cleanup.isPending(RUN));
        assertTrue(store.stopped);
        assertEquals(0, supervisor.stops.size());
        assertEquals(List.of(RunEndReason.FAILED), store.settledReasons());
    }

    /**
     * The cleanup retry is the second writer of an ending. When the direct write failed, the durable stop
     * request — not the transport's UNKNOWN — decides the reason, exactly as the journal does.
     */
    @Test
    void retryAppliesTheDurableStopRequestWhenNoNativeTerminalWasObserved() {
        store.stopRequested = true;
        store.failSettle = 1;
        cleanup.finish(RUN, unknown(), ProcessKnowledge.MUST_PROVE_STOP);
        assertTrue(cleanup.isPending(RUN), "the failed direct write leaves the ending to the retry");

        cleanup.retryPending();

        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void retryKeepsAnObservedNativeTerminalEvenWhenAStopWasRequested() {
        store.stopRequested = true;
        store.failSettle = 1;
        cleanup.finish(RUN, new SettlementIntent(RunEndReason.UNKNOWN, "native_timeout", INTEGRITY, true),
            ProcessKnowledge.MUST_PROVE_STOP);

        cleanup.retryPending();

        assertEquals(List.of(RunEndReason.UNKNOWN), store.settledReasons(),
            "an ending the driver observed is evidence the stop request cannot rewrite");
        assertEquals("native_timeout", store.settled.getFirst().nativeOutcome());
        assertEquals(INTEGRITY, store.settled.getFirst().output());
    }

    @Test
    void expiredExecutorWaitHandsTheEndingToTheStop() {
        cleanup.executorStarted(RUN);
        cleanup.finish(RUN, cancelled("stop_confirmed"), ProcessKnowledge.MUST_PROVE_STOP);
        assertTrue(store.settled.isEmpty(), "the stop waits while the executor may still report");
        assertFalse(cleanup.waitForExecutor(RUN, java.time.Duration.ofMillis(5)));

        // The budget expired: the stop is the authority, so a blocked handshake cannot keep the run.
        cleanup.releaseExecutorWait(RUN);
        cleanup.retryNow(RUN);

        assertEquals(List.of(RunEndReason.CANCELLED), store.settledReasons());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void registerEndingTakesOverALiveRunInsteadOfWaitingForIt() {
        cleanup.executorStarted(RUN);
        // The delivery of a decision already failed: this ending cannot wait for a report that will
        // never come, so the caller takes it over explicitly.
        cleanup.registerEnding(RUN, new SettlementIntent(RunEndReason.UNKNOWN, "decision_delivery_unknown", null),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryNow(RUN);

        assertTrue(store.stopped);
        assertEquals(List.of(RunEndReason.UNKNOWN), store.settledReasons());
        assertEquals("decision_delivery_unknown", store.settled.getFirst().nativeOutcome());
        assertFalse(cleanup.isPending(RUN));
    }

    @Test
    void plainRegistrationStillWaitsForALiveExecutor() {
        cleanup.executorStarted(RUN);
        cleanup.register(RUN, new SettlementIntent(RunEndReason.UNKNOWN, "dispatch_failed", null),
            ProcessKnowledge.MUST_PROVE_STOP);
        cleanup.retryNow(RUN);

        assertTrue(store.settled.isEmpty(), "a live executor keeps its ending until it reports");
        assertTrue(cleanup.isPending(RUN));
    }

    private static SettlementIntent completed(String outcome) {
        return new SettlementIntent(RunEndReason.COMPLETED, outcome, null);
    }

    private static SettlementIntent cancelled(String outcome) {
        return new SettlementIntent(RunEndReason.CANCELLED, outcome, null);
    }

    private static SettlementIntent unknown() {
        return new SettlementIntent(RunEndReason.UNKNOWN, "dispatch_failed", null);
    }

    private static final class FakeStore implements RunCleanupService.Store {
        boolean started = true;
        boolean terminal;
        boolean stopRequested;
        RunEndReason endReason = RunEndReason.COMPLETED;
        boolean stopped;
        boolean missing;
        int readFails;
        int failRecordStopped;
        int failSettle;
        Runnable afterSettle = () -> { };
        final List<SettlementIntent> settled = new ArrayList<>();

        List<RunEndReason> settledReasons() {
            return settled.stream().map(SettlementIntent::reason).toList();
        }

        @Override public Optional<TaskRunRepository.TaskRun> find(UUID runId) {
            if (readFails > 0) {
                readFails--;
                throw new IllegalStateException("database read failed");
            }
            if (missing) return Optional.empty();
            return Optional.of(new TaskRunRepository.TaskRun(runId, PROJECT, CONVERSATION, 1,
                "idem", "do", null, terminal ? TaskRunRepository.ENDED : TaskRunRepository.STOPPING,
                terminal ? endReason : null, null, "agentsmaster-run-" + runId, 0,
                TaskRunRepository.OutputIntegrity.CLEAN, started ? Instant.now() : null,
                stopRequested ? Instant.now() : null,
                stopped ? Instant.now() : null, terminal ? Instant.now() : null));
        }

        @Override public boolean recordStopped(UUID runId) {
            if (failRecordStopped > 0) {
                failRecordStopped--;
                throw new IllegalStateException("stop fact write failed");
            }
            stopped = true;
            return true;
        }

        @Override public OptionalLong settle(UUID runId, SettlementIntent intent) {
            if (failSettle > 0) {
                failSettle--;
                throw new IllegalStateException("terminal write failed");
            }
            settled.add(intent);
            terminal = true;
            endReason = intent.reason();
            afterSettle.run();
            return OptionalLong.of(1);
        }
    }

    private static final class FakeSupervisor implements ProcessSupervisor {
        final List<String> stops = new ArrayList<>();
        final List<String> releases = new ArrayList<>();
        volatile StopOutcome outcome = StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);
        int failRelease;
        CountDownLatch stopEntered;
        CountDownLatch releaseStop;

        @Override public RunHandle launch(String runId, LaunchSpec spec) {
            throw new UnsupportedOperationException("cleanup never launches");
        }

        @Override public StopOutcome stop(String runId) {
            stops.add(runId);
            if (stopEntered != null) {
                stopEntered.countDown();
                try {
                    if (!releaseStop.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("test did not release the stop budget");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while waiting in the stop budget", interrupted);
                }
            }
            return outcome;
        }

        @Override public void release(String runId) {
            releases.add(runId);
            if (failRelease > 0) {
                failRelease--;
                throw new IllegalStateException("release failed");
            }
        }

        @Override public EndFacts endFacts(String runId) {
            return EndFacts.unknown();
        }
    }
}
