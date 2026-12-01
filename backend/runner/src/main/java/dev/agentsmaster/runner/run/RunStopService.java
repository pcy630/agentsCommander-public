package dev.agentsmaster.runner.run;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runner.run.RunCleanupService.ProcessKnowledge;
import java.util.Objects;
import java.util.UUID;

/**
 * The one way a user stops a run (T1.10).
 *
 * <p>The request is written and read back from the same UPDATE under the run's {@link RunControlGate};
 * the returned {@code started_at} decides whether this run ever had a process. The cleanup service owns
 * everything after that: it stops the group when a launch may have happened, writes the stop fact only
 * on proof, settles the strongest registered intent and reads both facts back. The stop service never
 * writes a terminal itself, so R01's native candidate cannot be overwritten by a bare {@code CANCELLED}.
 *
 * <p>An unconfirmed stop, a supervisor exception, or a stop fact/ending that could not be committed
 * leaves the run registered for the scanner. Only a readback of {@code terminal} plus a stop proof (or
 * a run that was never claimed) is reported as {@link Outcome#STOPPED}.
 *
 * <p>The protocol is asked to interrupt too, but only as a request. Its answer is not evidence of
 * stopping: the supervisor is the only authority on whether the group is gone.
 */
public final class RunStopService {

    /** How long one cancel notification may hold the stop path before the supervisor takes over. */
    static final long CANCEL_WRITE_BUDGET_MS = 1_000;

    /** What one stop attempt achieved; callers display it rather than deriving their own verdict. */
    public enum Outcome {
        /** The run is ended and its process group is provably gone (or never existed). */
        STOPPED,
        /** The run had already ended; nothing was changed. */
        ALREADY_ENDED,
        /** A stop was requested but the ending or stop proof is not durable; the run keeps its slot. */
        UNCONFIRMED,
        /** No such run. */
        NOT_FOUND
    }

    private final TaskRunRepository runs;
    private final LiveDrivers drivers;
    private final RunControlGate gate;
    private final RunCleanupService cleanup;

    public RunStopService(TaskRunRepository runs, LiveDrivers drivers, RunControlGate gate,
                          RunCleanupService cleanup) {
        this.runs = Objects.requireNonNull(runs, "runs");
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
    }

    public Outcome stop(UUID runId) {
        var requested = gate.withRun(runId, () -> {
            var updated = runs.requestStop(runId);
            updated.ifPresent(run -> registerStop(runId, run));
            return updated;
        });

        ProcessKnowledge knowledge;
        SettlementIntent stop;
        if (requested.isPresent()) {
            var run = requested.get();
            knowledge = knowledgeFor(run);
            stop = stopIntent(run);
        } else {
            var current = runs.find(runId);
            if (current.isEmpty()) return Outcome.NOT_FOUND;
            if (current.get().terminal()) return Outcome.ALREADY_ENDED;
            // Another stop already owns the request; the current STOPPING row decides the knowledge.
            var run = current.get();
            knowledge = knowledgeFor(run);
            stop = stopIntent(run);
            gate.withRun(runId, () -> {
                registerStop(runId, run);
                return null;
            });
        }

        // The interrupt is a request to the protocol; neither its result nor its failure is a stop proof.
        // Both halves are bounded: the driver's notify() writes synchronously, so the method can block on a
        // full pipe before any future exists. A budget that expires is recorded, and the supervisor stop
        // (which owns the ending) still runs afterwards.
        drivers.find(runId).ifPresent(driver -> BoundedStage.await(driver::interrupt,
            CANCEL_WRITE_BUDGET_MS, "cancel write"));

        try {
            // Registration above already carries the stop intent; this call owns the stop budget and the
            // durable ending, outside the gate.
            cleanup.finish(runId, stop, knowledge);
        } catch (RuntimeException failed) {
            System.getLogger(RunStopService.class.getName()).log(System.Logger.Level.WARNING,
                "Stop cleanup failed for run " + runId, failed);
            return Outcome.UNCONFIRMED;
        }
        var outcome = outcomeFromFacts(runId);
        if (outcome == Outcome.UNCONFIRMED) {
            // A running executor may still hold a native terminal. Bound only the executor-report
            // wait; when the budget expires the stop takes the ending over, so a blocked handshake
            // cannot keep the run (and its capacity) occupied forever. This does not bound database
            // or supervisor calls.
            var reportBudget = java.time.Duration.ofSeconds(5);
            long reportDeadline = System.nanoTime() + reportBudget.toNanos();
            if (cleanup.waitForExecutor(runId, reportBudget)) {
                // A reported executor may still own the cleanup pass that commits its candidate.
                // Observe that pass within the remaining report budget, then use the same factual readback.
                cleanup.retryNowAndAwait(runId, java.time.Duration.ofNanos(
                    Math.max(0, reportDeadline - System.nanoTime())));
            } else {
                // The budget expired: stop waiting, and settle from the stop fact this request already
                // proved. A run whose stop was not proven keeps its entry for the retry interval; this
                // path never spends a second stop budget.
                cleanup.releaseExecutorWait(runId);
                cleanup.retryWithoutStop(runId);
            }
            outcome = outcomeFromFacts(runId);
        }
        return outcome;
    }

    /** Registers the stop intent; a never-claimed run also gets the same-gate zero-launch proof. */
    private void registerStop(UUID runId, TaskRunRepository.TaskRun run) {
        var intent = stopIntent(run);
        if (run.startedAt() == null) cleanup.proveNeverLaunched(runId, intent);
        cleanup.register(runId, intent, knowledgeFor(run));
    }

    private Outcome outcomeFromFacts(UUID runId) {
        var found = runs.find(runId);
        if (found.isEmpty()) return Outcome.NOT_FOUND;
        var run = found.get();
        if (!run.terminal()) return Outcome.UNCONFIRMED;
        if (run.startedAt() != null && !run.stopped()) return Outcome.UNCONFIRMED;
        return Outcome.STOPPED;
    }

    private static ProcessKnowledge knowledgeFor(TaskRunRepository.TaskRun run) {
        return run.startedAt() == null ? ProcessKnowledge.NEVER_LAUNCHED : ProcessKnowledge.MUST_PROVE_STOP;
    }

    private static SettlementIntent stopIntent(TaskRunRepository.TaskRun run) {
        return run.startedAt() == null
            ? new SettlementIntent(RunEndReason.CANCELLED, "cancelled_before_start", null)
            : new SettlementIntent(RunEndReason.CANCELLED, "stop_confirmed", null);
    }
}
