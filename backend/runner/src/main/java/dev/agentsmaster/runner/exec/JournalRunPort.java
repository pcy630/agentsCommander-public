package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.run.RunCleanupService;
import dev.agentsmaster.runner.run.RunControlGate;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * {@link TaskExecutor.RunPort} over {@code task_run}: the pipeline asks this class whether the run is
 * still live, and hands it the two writes that end a run — the three output facts and the terminal row.
 *
 * <p>{@code active()} is polled on every executor iteration, so it caches one database read for
 * {@link #STATE_TTL}. A cached "active" can only delay a stop by a quarter second; the terminal write is
 * still guarded by {@code where state<>'ENDED'}, so a stale cache can never overwrite an outcome. A read
 * that fails is not a read that says the run ended: an unreadable row keeps the run alive and occupied
 * until the facts can be read again.
 *
 * <p>A run that is {@code STOPPING} reads as inactive on purpose: the stop path owns the ending from that
 * moment, and a reader that kept writing would race it for the same terminal row.
 */
public final class JournalRunPort implements TaskExecutor.RunPort {
    static final Duration STATE_TTL = Duration.ofMillis(250);

    /**
     * The two durable operations this port performs. It exists so the port's own decisions — an
     * unreadable row is not a report of an ending, a durable stop intent outranks a bare
     * {@code UNKNOWN} — can be proven without a database; the SQL stays in the repositories.
     */
    interface Facts {
        Optional<TaskRunRepository.TaskRun> find(UUID runId);

        OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome,
                            TaskRunRepository.OutputIntegrity output);

        static Facts of(TaskRunRepository runs, RunJournal journal) {
            Objects.requireNonNull(runs, "runs");
            Objects.requireNonNull(journal, "journal");
            return new Facts() {
                @Override public Optional<TaskRunRepository.TaskRun> find(UUID runId) {
                    return runs.find(runId);
                }

                @Override public OptionalLong settle(UUID runId, RunEndReason reason, String nativeOutcome,
                                                     TaskRunRepository.OutputIntegrity output) {
                    return journal.settle(runId, reason, nativeOutcome, output);
                }
            };
        }
    }

    private final Facts facts;
    private final UUID runId;
    private final Clock clock;
    private final RunControlGate gate;
    private final DecisionRecorder decisions;
    private final RunCleanupService cleanup;
    private boolean cachedActive = true;
    private Instant checkedAt = Instant.MIN;

    public JournalRunPort(TaskRunRepository runs, RunJournal journal, UUID runId, Clock clock) {
        this(runs, journal, runId, clock, new RunControlGate(), DecisionRecorder.NONE, null);
    }

    public JournalRunPort(TaskRunRepository runs, RunJournal journal, UUID runId, Clock clock,
                          DecisionRecorder decisions) {
        this(runs, journal, runId, clock, new RunControlGate(), decisions, null);
    }

    public JournalRunPort(TaskRunRepository runs, RunJournal journal, UUID runId, Clock clock,
                          RunControlGate gate, DecisionRecorder decisions) {
        this(runs, journal, runId, clock, gate, decisions, null);
    }

    public JournalRunPort(TaskRunRepository runs, RunJournal journal, UUID runId, Clock clock,
                          RunControlGate gate, DecisionRecorder decisions, RunCleanupService cleanup) {
        this(Facts.of(runs, journal), runId, clock, gate, decisions, cleanup);
    }

    /** For tests that need the port's decisions without SQL; production always builds {@link Facts#of}. */
    JournalRunPort(Facts facts, UUID runId, Clock clock, RunControlGate gate, DecisionRecorder decisions,
                   RunCleanupService cleanup) {
        this.facts = Objects.requireNonNull(facts, "facts");
        this.runId = Objects.requireNonNull(runId, "runId");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.cleanup = cleanup;
    }

    /**
     * Persists one native question before it can be shown.
     *
     * <p>The decision is written from the frame the driver already normalized: the typed native reference
     * travels as JSON, so the number {@code 7} and the string {@code "7"} stay two different questions. A
     * failed insert is not swallowed — the executor treats it as lost output rather than showing a card
     * whose answer could never be delivered.
     */
    @Override public void onDecision(RawAgentEvent frame) {
        decisions.record(runId, frame.payload());
    }

    @Override public synchronized boolean active() {
        var now = clock.instant();
        if (!cachedActive) return false;
        if (Duration.between(checkedAt, now).compareTo(STATE_TTL) < 0) return true;
        checkedAt = now;
        try {
            cachedActive = facts.find(runId)
                .map(run -> !run.terminal() && !TaskRunRepository.STOPPING.equals(run.state()))
                .orElse(false);
        } catch (RuntimeException unreadable) {
            // This method answers one question: did someone else already end this run? A database that
            // cannot answer has not answered it, and ending a healthy turn as OUTPUT_LOST over a
            // recoverable outage is the one mistake the distinction exists to prevent. The run stays
            // alive and keeps its slot; the next poll asks the same question again.
            System.getLogger(JournalRunPort.class.getName()).log(System.Logger.Level.WARNING,
                "run " + runId + " state is unreadable; the run keeps running and keeps its slot", unreadable);
            cachedActive = true;
        }
        return cachedActive;
    }

    /**
     * The proof of a persisted ending. Empty is "cannot read", not "no terminal": the caller must treat
     * both a missing row and a query failure as unproven, which is why this returns the fact rather than
     * a boolean.
     */
    @Override public Optional<TaskExecutor.RunPort.PersistedEnd> persistedEnd() {
        return facts.find(runId).map(run ->
            new TaskExecutor.RunPort.PersistedEnd(run.state(), run.terminal(), run.output().complete()));
    }

    @Override public OptionalLong settle(RunEndReason reason, String nativeOutcome,
                                         TaskRunRepository.OutputIntegrity integrity) {
        return settle(reason, nativeOutcome, integrity, false);
    }

    @Override public OptionalLong settle(RunEndReason reason, String nativeOutcome,
                                         TaskRunRepository.OutputIntegrity integrity, boolean nativeTerminalObserved) {
        if (cleanup == null) {
            return gate.withRun(runId, () ->
                facts.settle(runId, withStopIntent(reason, nativeTerminalObserved), nativeOutcome, integrity));
        }
        try {
            // Responsibility exists before the terminal SQL can block, but the entry is only created
            // when this run is actually settling: a long healthy turn never becomes a cleanup target.
            var settled = gate.withRun(runId, () -> {
                var effective = withStopIntent(reason, nativeTerminalObserved);
                cleanup.awaitExecutor(runId, new SettlementIntent(effective, nativeOutcome, integrity, nativeTerminalObserved),
                    ProcessKnowledge.MUST_PROVE_STOP);
                return facts.settle(runId, effective, nativeOutcome, integrity);
            });
            // The stop budget must not run under the gate that just committed the ending.
            cleanup.executorSettled(runId, null);
            return settled;
        } catch (RuntimeException failed) {
            // The executor has yielded its candidate; the scanner may now retry the write itself.
            cleanup.executorSettled(runId, null);
            throw failed;
        }
    }

    /**
     * The reason the terminal row must show. A durable user stop request outranks a bare
     * {@code UNKNOWN}, because a force-killed transport reports the same unknown
     * ending whether or not anyone cancelled the run. Nothing else is rewritten: a native outcome stays
     * what it is, and a row that cannot be read proves no stop intent at all.
     *
     * <p>Called while holding the run gate, which is where every stop intent and the terminal write are
     * ordered, so the read cannot miss a stop that another writer is about to commit.
     */
    private RunEndReason withStopIntent(RunEndReason reason, boolean nativeTerminalObserved) {
        if (reason != RunEndReason.UNKNOWN || nativeTerminalObserved) return reason;
        Optional<TaskRunRepository.TaskRun> row;
        try {
            row = facts.find(runId);
        } catch (RuntimeException unreadable) {
            return reason;
        }
        return row.map(run -> RunCleanupService.stopRequestedReason(reason, nativeTerminalObserved, run.stopRequestedAt()))
            .orElse(reason);
    }
}
