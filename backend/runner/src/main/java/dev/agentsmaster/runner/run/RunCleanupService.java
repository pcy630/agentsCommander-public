package dev.agentsmaster.runner.run;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single owner of "this run was claimed, but its ending and/or stop fact are not durable yet"
 * (design §3.3).
 *
 * <p>Every dispatcher exit, a refused worker submission and an unconfirmed stop register the run here.
 * A retry is one repeatable pass: read the committed facts, prove the process group gone when that is
 * still needed, write the stop fact only on proof, settle the strongest known intent when there is no
 * ending, then read both facts back. Only a readback of {@code terminal && stopped} releases the
 * supervisor handle and removes the entry; a database failure, an unconfirmed stop, a missing row or an
 * unreadable row keeps the entry exactly as it was.
 *
 * <p>All registration, merging, reading, writing and removal happen under the run's
 * {@link RunControlGate}; the supervisor stop itself runs outside it because it may spend a stop budget.
 * Removal is conditional on the entry observed by that attempt, so a retry that started earlier can
 * never delete a stop intent registered meanwhile.
 *
 * <p>Intent is evidence, not a status to invent. A caller may pass {@code null}; {@code UNKNOWN} with
 * the {@code dispatch_failed} marker is written only when the run is still unsettled and no stronger
 * candidate was registered. A known reason is never downgraded to {@code UNKNOWN} by a stale retry.
 */
public final class RunCleanupService {

    /** How long the protocol's own session close may hold the cleanup pass before the stop takes over. */
    public static final long PREPARE_CLOSE_BUDGET_MS = 5_000;

    /** What this JVM knows about the process group at registration time. */
    public enum ProcessKnowledge {
        /** This JVM is the only launcher and provably did not call launch. */
        NEVER_LAUNCHED,
        /** A launch may have happened; only a confirmed supervisor stop may write the stop fact. */
        MUST_PROVE_STOP
    }

    /** The durable facts the cleanup pass needs, kept separate so its retry logic is testable. */
    public interface Store {
        Optional<TaskRunRepository.TaskRun> find(UUID runId);

        boolean recordStopped(UUID runId);

        OptionalLong settle(UUID runId, SettlementIntent intent);

        static Store of(TaskRunRepository runs, RunJournal journal) {
            Objects.requireNonNull(runs, "runs");
            Objects.requireNonNull(journal, "journal");
            return new Store() {
                @Override public Optional<TaskRunRepository.TaskRun> find(UUID runId) {
                    return runs.find(runId);
                }

                @Override public boolean recordStopped(UUID runId) {
                    return runs.recordStopped(runId);
                }

                @Override public OptionalLong settle(UUID runId, SettlementIntent intent) {
                    return journal.settle(runId, intent.reason(), intent.nativeOutcome(), intent.output());
                }
            };
        }
    }

    private static final SettlementIntent FALLBACK =
        new SettlementIntent(RunEndReason.UNKNOWN, "dispatch_failed", null);

    /** The ending a startup leftover gets: the same marker the startup sweep writes. */
    private static final SettlementIntent STARTUP_INTERRUPT =
        new SettlementIntent(RunEndReason.INTERRUPTED, "interrupted_at_startup", null);

    private record Pending(SettlementIntent intent, ProcessKnowledge knowledge, boolean awaitingExecutor,
                           boolean executorReported, boolean launchExcluded) {}

    private record Plan(Pending pending, boolean needStop) {}

    private final Store store;
    private final ProcessSupervisor supervisor;
    /** Only one cleanup pass may perform close/stop/apply for a run; removed on every pass exit. */
    private final ConcurrentHashMap<UUID, Attempt> attemptsInFlight = new ConcurrentHashMap<>();
    /** Completion means this pass exited, never that its stop or settlement succeeded. */
    private record Attempt(Thread owner, java.util.concurrent.CompletableFuture<Void> completed) {}
    /** Where a live driver may still be found; empty when the service was built without one. */
    private final java.util.function.Function<UUID, java.util.Optional<dev.agentsmaster.adapter_api.driver.AgentDriver>> drivers;
    private final RunControlGate gate;
    private final Predicate<UUID> neverSubmitted;
    private final ConcurrentHashMap<UUID, Pending> pending = new ConcurrentHashMap<>();
    // In-process only. This does not create a cleanup entry for a healthy, running executor.
    private final ConcurrentHashMap<UUID, java.util.concurrent.CompletableFuture<Void>> liveExecutors = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, java.util.concurrent.CompletableFuture<Void>> executorReports = new ConcurrentHashMap<>();
    private volatile Runnable wake = () -> { };

    public RunCleanupService(Store store, ProcessSupervisor supervisor, RunControlGate gate) {
        this(store, supervisor, gate, () -> { });
    }
    public RunCleanupService(Store store, ProcessSupervisor supervisor, RunControlGate gate, Runnable wake) {
        this(store, supervisor, gate, wake, id -> true);
    }

    public RunCleanupService(Store store, ProcessSupervisor supervisor, RunControlGate gate, Runnable wake,
                             Predicate<UUID> neverSubmitted) {
        this(store, supervisor, gate, wake, neverSubmitted, runId -> java.util.Optional.empty());
    }

    /**
     * The production shape: the cleanup pass can still reach the run's live driver.
     *
     * <p>It is the same cleanup owner, not a second lifecycle: the driver lookup is used only to give the
     * protocol one bounded close before this service spends its supervisor stop budget.
     */
    public RunCleanupService(Store store, ProcessSupervisor supervisor, RunControlGate gate, Runnable wake,
                             Predicate<UUID> neverSubmitted,
                             java.util.function.Function<UUID, java.util.Optional<dev.agentsmaster.adapter_api.driver.AgentDriver>> drivers) {
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.neverSubmitted = Objects.requireNonNull(neverSubmitted, "neverSubmitted");
        this.store = Objects.requireNonNull(store, "store");
        this.supervisor = Objects.requireNonNull(supervisor, "supervisor");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.wake = Objects.requireNonNull(wake, "wake");
    }

    /** Binds the queue's wake signal once the executor exists (the bean graph has no cycle). */
    public void wakeWith(Runnable wake) {
        this.wake = Objects.requireNonNull(wake, "wake");
    }

    /**
     * Registers the run and makes one bounded cleanup attempt. The registration survives any failure and
     * is retried by {@link #retryPending()}. Whether settlement is allowed is decided inside the gate from
     * the entry current at that moment, never from a snapshot taken outside it.
     */
    public void finish(UUID runId, SettlementIntent intent, ProcessKnowledge knowledge) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(knowledge, "knowledge");
        merge(runId, intent, knowledge, null, false, false);
        attempt(runId);
    }

    /**
     * Registers without attempting. Used by an unconfirmed stop so the retry interval, not the HTTP
     * request, owns the next stop attempt.
     */
    public void register(UUID runId, SettlementIntent intent, ProcessKnowledge knowledge) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(knowledge, "knowledge");
        merge(runId, intent, knowledge, null, false, false);
    }

    /**
     * Registers an ending for a live run whose driver can no longer continue it. Unlike {@link #register},
     * this takes the ending over from the executor on purpose: the caller has decided the turn cannot end
     * by itself, so the retry must be allowed to write the terminal instead of waiting for a report that
     * will never come.
     */
    public void registerEnding(UUID runId, SettlementIntent intent, ProcessKnowledge knowledge) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(knowledge, "knowledge");
        merge(runId, intent, knowledge, false, false, false);
    }

    /**
     * Registers a claimed run whose executor is about to settle. Retries may prove the process group gone
     * and record the stop fact, but they must not write a generic terminal ahead of the executor's
     * candidate. {@link #executorSettled(UUID, SettlementIntent)} clears the wait.
     */
    public void awaitExecutor(UUID runId, SettlementIntent intent, ProcessKnowledge knowledge) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(knowledge, "knowledge");
        merge(runId, intent, knowledge, true, false, false);
    }

    /** Registers an executor before it can observe native frames, without scheduling a stop. */
    public void executorStarted(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        gate.withRun(runId, () -> {
            var reported = new java.util.concurrent.CompletableFuture<Void>();
            if (liveExecutors.putIfAbsent(runId, reported) != null)
                throw new IllegalStateException("executor already registered");
            executorReports.put(runId, reported);
            pending.computeIfPresent(runId, (ignored, old) -> new Pending(old.intent(), old.knowledge(),
                !old.executorReported(), old.executorReported(), old.launchExcluded()));
            return null;
        });
    }

    /** Waits only a bounded time; an unreported executor remains pending for the scanner. */
    public boolean waitForExecutor(UUID runId) {
        return waitForExecutor(runId, java.time.Duration.ofSeconds(5));
    }

    boolean waitForExecutor(UUID runId, java.time.Duration budget) {
        var future = executorReports.get(runId);
        if (future == null) {
            // No registered reporter: only the entry itself can say whether a verdict already arrived.
            // "Nothing to wait for" is not "the verdict arrived", or a stop would spend a second budget.
            var entry = pending.get(runId);
            return entry != null && entry.executorReported();
        }
        try {
            future.get(budget.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
            // An unconfirmed outcome retains its cleanup entry; no evidence is invented.
        }
        return false;
    }

    /** The executor's verdict arrived (possibly null when it committed its own terminal). */
    public void executorSettled(UUID runId, SettlementIntent intent) {
        executorSettled(runId, intent, false);
    }

    /**
     * Stops waiting for the executor and lets the retry write the ending that is already registered.
     *
     * <p>Only the bounded wait in the stop path calls this, after its budget expired: the stop is the
     * authority once the executor had its chance to report, and the terminal compare-and-set keeps a
     * later report from rewriting the row.
     */
    public void releaseExecutorWait(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        gate.withRun(runId, () -> {
            pending.computeIfPresent(runId, (ignored, old) -> new Pending(old.intent(), old.knowledge(),
                false, old.executorReported(), old.launchExcluded()));
            return null;
        });
    }

    /** The completion callback is ignored when the journal already reported this executor. */
    public void executorCompletedIfLive(UUID runId, SettlementIntent intent) {
        executorSettled(runId, intent, true);
    }

    private void executorSettled(UUID runId, SettlementIntent intent, boolean requireLive) {
        var accepted = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.CompletableFuture<Void> future;
        try {
            future = gate.withRun(runId, () -> {
                var registered = liveExecutors.get(runId);
                if (requireLive && registered == null) return null;
                if (registered != null) liveExecutors.remove(runId, registered);
                accepted.set(true);
                merge(runId, intent, ProcessKnowledge.MUST_PROVE_STOP, false, false, true);
                return registered;
            });
        } catch (RuntimeException unreadable) {
            // The executor is gone either way; a waiter must not keep sleeping on a verdict that the
            // failed registration never recorded.
            var registered = executorReports.remove(runId);
            if (registered != null) registered.complete(null);
            throw unreadable;
        }
        if (!accepted.get()) return;
        try {
            // Wake a bounded waiter as soon as the verdict is registered. Completing this after the
            // cleanup attempt would hide the verdict behind the supervisor's stop budget, which is
            // longer than the waiter's own budget, and the waiter would always time out.
            if (future != null) {
                future.complete(null);
                executorReports.remove(runId, future);
            }
            attempt(runId);
        } finally {
            if (future != null) {
                future.complete(null);
                executorReports.remove(runId, future);
            }
        }
    }

    /**
     * The reason a durable stop request decides. Both writers of an ending — the journal's direct write
     * and this service's retry — must apply the same rule, or a failed direct write changes the story.
     * An observed native terminal is never rewritten, and {@code stopped_at} alone proves nothing.
     */
    public static RunEndReason stopRequestedReason(RunEndReason reason, boolean nativeTerminalObserved,
                                                   java.time.Instant stopRequestedAt) {
        if (reason != RunEndReason.UNKNOWN || nativeTerminalObserved || stopRequestedAt == null) return reason;
        return RunEndReason.CANCELLED;
    }

    /**
     * Records a zero-launch proof. Only a caller that holds the run gate and has re-read the row after
     * excluding a late launch may call this; the proof is sticky and overrides a conservative
     * {@link ProcessKnowledge#MUST_PROVE_STOP} registered earlier by the stop path.
     */
    public void proveNeverLaunched(UUID runId, SettlementIntent intent) {
        Objects.requireNonNull(runId, "runId");
        if (!gate.heldByCurrentThread(runId))
            throw new IllegalStateException("proveNeverLaunched requires the run gate");
        merge(runId, intent, ProcessKnowledge.NEVER_LAUNCHED, null, true, false);
    }

    /**
     * Registers a run the previous process left in flight, before the startup sweep touches it.
     *
     * <p>Registration has to come first: the sweep spends a stop budget per run, so a crash in the middle
     * of it must leave every still-dirty run on the retry list rather than only the ones it reached. The
     * candidate ending is the same {@code INTERRUPTED} the sweep writes, so a retry that outlives the
     * sweep cannot invent a different story for the same run; a row that already carries an ending keeps
     * it, because only the stop fact is written for a terminal row.
     */
    public void registerStartup(StartupReaper.StartedRun run) {
        Objects.requireNonNull(run, "run");
        if (run.terminal() && run.stopped()) return; // both facts are committed: nothing to reconcile
        register(run.runId(), STARTUP_INTERRUPT, ProcessKnowledge.MUST_PROVE_STOP);
    }

    /**
     * One retry for a single run, so a caller that registered inside a lock can spend the stop budget
     * after releasing it.
     */
    public void retryNow(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        attempt(runId);
    }

    /**
     * A stop caller may observe the pass it joined before rereading the durable facts.
     * Void/reentrant retries still coalesce immediately. Waiting never occurs under the run gate or on
     * a pass owned by this thread, and it shares the caller's remaining executor-report budget.
     */
    void retryNowAndAwait(UUID runId, java.time.Duration budget) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(budget, "budget");
        if (budget.isNegative()) throw new IllegalArgumentException("budget must not be negative");
        // Check before claiming: a new owner performs close/stop synchronously. A gate holder
        // must leave this retry to a later caller outside the gate, even when no pass exists yet.
        if (gate.heldByCurrentThread(runId)) return;
        long deadline = System.nanoTime() + budget.toNanos();
        Attempt observed = attempt(runId);
        if (observed.owner() == Thread.currentThread() || observed.completed().isDone()) return;
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) return;
        try {
            observed.completed().get(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unconfirmed) {
            // Only a later read of terminal + stopped can decide the outcome; no shared stage is cancelled.
        }
    }

    /**
     * One retry that never spends a supervisor stop budget, for a caller that already spent its own.
     *
     * <p>A run whose stop was not proven keeps its entry untouched: writing the stop fact here would
     * claim a proof this call does not have.
     */
    public void retryWithoutStop(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        gate.withRun(runId, () -> {
            apply(runId, false);
            return null;
        });
    }

    /** One retry pass over every pending run; each run is independent and bounded by its own facts. */
    public void retryPending() {
        for (UUID runId : List.copyOf(pending.keySet())) {
            try {
                attempt(runId);
            } catch (RuntimeException failure) {
                // A retry that cannot read or write keeps its entry; the next tick asks again.
                System.getLogger(RunCleanupService.class.getName()).log(System.Logger.Level.WARNING,
                    "cleanup retry failed for run " + runId, failure);
            }
        }
    }

    /** Number of runs whose ending or stop fact is not yet durable. Diagnostics and tests. */
    public int pendingCount() {
        return pending.size();
    }

    /** Whether this run still has a pending cleanup entry. */
    public boolean isPending(UUID runId) {
        return pending.containsKey(runId);
    }

    private void merge(UUID runId, SettlementIntent intent, ProcessKnowledge knowledge,
                       Boolean awaitingOverride, boolean launchExcluded, boolean reportExecutor) {
        gate.withRun(runId, () -> {
            pending.compute(runId, (ignored, old) -> {
                boolean excluded = launchExcluded || (old != null && old.launchExcluded());
                ProcessKnowledge mergedKnowledge = excluded
                    ? ProcessKnowledge.NEVER_LAUNCHED
                    : stronger(old == null ? null : old.knowledge(), knowledge);
                boolean reported = reportExecutor || (old != null && old.executorReported());
                // Once the executor reported, a late await registration must not revive the wait: that
                // would leave an entry no callback clears. A live executor holds the ending only while the
                // caller has not explicitly taken it over (registerEnding).
                boolean awaiting = !reported && (awaitingOverride != null
                    ? awaitingOverride
                    : liveExecutors.containsKey(runId) || (old != null && old.awaitingExecutor()));
                return new Pending(preferred(old == null ? null : old.intent(), intent),
                    mergedKnowledge, awaiting, reported, excluded);
            });
            return null;
        });
    }

    /**
     * Gives the protocol one bounded session close before this pass spends its supervisor stop budget.
     *
     * <p>The owning cleanup pass calls this before spending its supervisor budget. A missing driver does
     * not prevent a later pass from finding one. A failure or timeout never proves that the process stopped;
     * the driver owns any sharing of its native close request across successive passes.
     */
    private void prepareNativeClose(UUID runId) {
        java.util.Optional<dev.agentsmaster.adapter_api.driver.AgentDriver> driver;
        try {
            driver = drivers.apply(runId);
        } catch (RuntimeException unreadable) {
            System.getLogger(RunCleanupService.class.getName()).log(System.Logger.Level.WARNING,
                "protocol close lookup failed for run " + runId, unreadable);
            return;
        }
        // Not bound (yet, or no longer): nothing is recorded, so a later pass can still close it.
        if (driver.isEmpty()) return;
        BoundedStage.await(driver.get()::prepareClose, PREPARE_CLOSE_BUDGET_MS, "cleanup prepareClose");
    }

    private Attempt attempt(UUID runId) {
        // Claim before lookup, and retain the claim through stop and durable readback. A concurrent or
        // reentrant void retry contributes through merge(), then leaves this pass to reread those facts.
        // It neither starts a competing close/stop nor waits on a dependency of its own callback.
        var owned = new Attempt(Thread.currentThread(), new java.util.concurrent.CompletableFuture<>());
        Attempt existing = attemptsInFlight.putIfAbsent(runId, owned);
        if (existing != null) return existing;
        try {
            attemptOwned(runId);
        } finally {
            attemptsInFlight.remove(runId, owned);
            // Completion and any observer continuations run outside the gate; failure still completes it.
            owned.completed().complete(null);
        }
        return owned;
    }

    private void attemptOwned(UUID runId) {
        Plan plan;
        try {
            plan = gate.withRun(runId, () -> plan(runId));
        } catch (RuntimeException unreadable) {
            // Unreadable facts prove nothing; the entry and the supervisor handle stay.
            return;
        }
        if (plan == null) return;
        // This pass owns the entire close/stop/apply sequence; other retries cannot overtake its close.
        // The native close remains bounded and never substitutes for supervisor stop evidence.
        prepareNativeClose(runId);
        if (plan.needStop()) {
            // The stop budget is spent outside the gate; awaitingExecutor still forbids a terminal write.
            StopOutcome outcome;
            try {
                outcome = supervisor.stop(runId.toString());
            } catch (RuntimeException unconfirmed) {
                return;
            }
            if (!(outcome instanceof StopOutcome.Stopped)) return;
        }
        // Writing the proof and the ending happens back inside the gate with the current entry re-read.
        try {
            gate.withRun(runId, () -> {
                apply(runId, plan.needStop());
                return null;
            });
        } catch (RuntimeException unreadable) {
            // Nothing is released on a failed read or write.
        }
    }

    /** Decides what this pass needs; a run that is already free is released from here. */
    private Plan plan(UUID runId) {
        Pending current = pending.get(runId);
        if (current == null) return null;
        var found = store.find(runId);
        if (found.isEmpty()) return null; // A missing row proves no terminal and no stop.
        var run = found.get();
        if (complete(run)) {
            complete(runId, current);
            return null;
        }
        boolean needStop = run.startedAt() != null && run.stoppedAt() == null
            && knowledge(current) == ProcessKnowledge.MUST_PROVE_STOP;
        return new Plan(current, needStop);
    }

    private void apply(UUID runId, boolean stopProven) {
        // Re-read inside the gate: awaitingExecutor and the merged intent may have changed while the
        // stop budget was running. A snapshot taken before that budget cannot decide the terminal.
        Pending current = pending.get(runId);
        if (current == null) return;
        var found = store.find(runId);
        if (found.isEmpty()) return;
        var run = found.get();

        if (run.startedAt() != null && run.stoppedAt() == null) {
            if (!stopProven && knowledge(current) == ProcessKnowledge.MUST_PROVE_STOP) return;
            try {
                if (knowledge(current) == ProcessKnowledge.NEVER_LAUNCHED && !neverSubmitted.test(runId)) return;
                if (!store.recordStopped(runId)) return;
            } catch (RuntimeException failed) {
                return;
            }
        }

        if (!run.terminal() && !current.awaitingExecutor()) {
            // Only the absence of a stronger candidate uses the fallback; a registered reason is kept.
            SettlementIntent candidate = current.intent() == null ? FALLBACK : current.intent();
            // The durable stop request is the authority this path cannot see: the journal applies the
            // same rule when it writes directly, so a retry that outlives a failed direct write must
            // not record the transport's UNKNOWN for a run the user asked to cancel. An observed
            // native terminal, even an unknown one, is never rewritten.
            var decided = stopRequestedReason(candidate.reason(), candidate.nativeTerminalObserved(),
                run.stopRequestedAt());
            if (decided != candidate.reason())
                candidate = new SettlementIntent(decided, candidate.nativeOutcome(), candidate.output(), false);
            try {
                store.settle(runId, candidate);
            } catch (RuntimeException failed) {
                return;
            }
        }

        var after = store.find(runId);
        if (after.isPresent() && complete(after.get())) complete(runId, current);
    }

    private static ProcessKnowledge knowledge(Pending pending) {
        return pending.launchExcluded() ? ProcessKnowledge.NEVER_LAUNCHED : pending.knowledge();
    }

    /**
     * Both facts are required before the entry may go: a terminal ending, and either a stop proof or the
     * fact that the run was never claimed (so there is no process to stop). A queued STOPPING row is not
     * complete here -- removing it would drop the pending settlement before its ending exists.
     */
    private static boolean complete(TaskRunRepository.TaskRun run) {
        return run.terminal() && (run.stopped() || run.startedAt() == null);
    }

    /**
     * Releases the per-run bookkeeping only after both committed facts are observed and the supervisor
     * forgot the run. A failed release keeps the entry so the next pass can retry; the conditional
     * remove is the guard against an old retry deleting a concurrent stop intent.
     */
    private void complete(UUID runId, Pending observed) {
        try {
            supervisor.release(runId.toString());
        } catch (RuntimeException failed) {
            return;
        }
        if (pending.remove(runId, observed)) wake.run();
    }

    /**
     * Keeps the most informative settlement candidate. An observed native terminal is authoritative,
     * even when its reason is UNKNOWN. A stop intent beats an UNKNOWN without such a terminal while
     * retaining the executor's output integrity. Other full candidates beat bare intents. Within the
     * same evidence level the first registration wins: the terminal CAS still decides only one commit.
     *
     * <p>Deliberate consequence: a native INTERRUPTED outranks a stop-derived CANCELLED. The rule that a
     * confirmed stop ends as CANCELLED applies to a run whose native ending was never observed; an ending
     * the driver did observe is evidence the stop cannot overwrite.
     */
    static SettlementIntent preferred(SettlementIntent existing, SettlementIntent incoming) {
        var merged = cancellationWithUnobservedOutput(existing, incoming);
        if (merged == null) merged = cancellationWithUnobservedOutput(incoming, existing);
        if (merged != null) return merged;
        return evidenceRank(incoming) > evidenceRank(existing) ? incoming : existing;
    }

    private static SettlementIntent cancellationWithUnobservedOutput(SettlementIntent cancellation,
                                                                      SettlementIntent unknown) {
        if (cancellation == null || cancellation.reason() != RunEndReason.CANCELLED || unknown == null
            || unknown.reason() != RunEndReason.UNKNOWN || unknown.nativeTerminalObserved() || unknown.output() == null)
            return null;
        return new SettlementIntent(cancellation.reason(), cancellation.nativeOutcome(),
            cancellation.output() == null ? unknown.output() : cancellation.output(), cancellation.nativeTerminalObserved());
    }

    private static int evidenceRank(SettlementIntent intent) {
        if (intent == null) return 0;
        if (intent.nativeTerminalObserved()) return 5;       // native terminal beats a stop-derived ending
        if (intent.output() != null) return 4;               // complete R01 candidate
        if (intent.reason() != RunEndReason.UNKNOWN) return 3; // known outcome, no integrity carried
        if (intent.nativeOutcome() != null && !intent.nativeOutcome().isBlank()) return 2;
        return 1;                                             // bare unknown
    }

    private static ProcessKnowledge stronger(ProcessKnowledge existing, ProcessKnowledge incoming) {
        if (existing == ProcessKnowledge.MUST_PROVE_STOP || incoming == ProcessKnowledge.MUST_PROVE_STOP)
            return ProcessKnowledge.MUST_PROVE_STOP;
        return ProcessKnowledge.NEVER_LAUNCHED;
    }
}
