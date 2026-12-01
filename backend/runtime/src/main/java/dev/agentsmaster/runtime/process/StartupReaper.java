package dev.agentsmaster.runtime.process;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Startup sweep over runs that already held execution when the previous process died (T1.9, R03).
 *
 * <p>Two rules decide every branch, and they are deliberately different for terminal and unsettled runs.
 *
 * <p><b>A terminal row keeps its ending.</b> If a run already carries an {@code end_reason}, the sweep may
 * only fill the missing stop fact: rewriting the ending here would silently overwrite the outcome the
 * native side proved. This is A1 — "cover the terminal row" means "release it", not "re-decide it".
 *
 * <p><b>An unsettled row is not allowed to stay unsettled.</b> A run that was started but never ended
 * occupies its project's serial position forever. If its process group is provably gone it is advanced to
 * {@code INTERRUPTED} with the {@code interrupted_at_startup} marker (A3); if the process is still alive it
 * is stopped first, and only a confirmed stop allows the same advance.
 *
 * <p><b>Doubt is never a verdict.</b> Three situations leave a row pending for the next attempt: the
 * supervisor cannot prove whether the process group exists, the stop could not be confirmed within its
 * window, or the run was settled concurrently by someone else. Announcing a stop that was not proven is
 * exactly the failure I2 forbids.
 *
 * <p>Since R03 the sweep is split into {@link #inventory()} and {@link #reap(List)}. The split exists for
 * one reason: the caller registers every leftover run with the cleanup service <em>before</em> the first
 * stop is attempted, so a single unprovable run can no longer take the rest of the list down with it. The
 * pass only ever touches the list it was handed — a run started by this JVM after the inventory is not
 * part of a restart.
 */
public final class StartupReaper {

    /**
     * One run that had been handed execution.
     *
     * @param terminal the row already has an end reason and must never be re-decided
     * @param stopped  the process-group fact is already recorded
     */
    public record StartedRun(UUID runId, boolean terminal, boolean stopped) {
        public StartedRun {
            Objects.requireNonNull(runId, "runId");
        }
    }

    /** The durable facts the sweep needs, so this class owns no SQL and no state vocabulary. */
    public interface RunFacts {
        /** Every run that still owns execution, whatever its state. One call per startup. */
        List<StartedRun> started();
        /** Records that the process group is provably gone; false when the row disappeared. */
        boolean recordStopped(UUID runId);
        /** Advances an unsettled run to {@code INTERRUPTED}; false when it was settled meanwhile. */
        boolean interruptAtStartup(UUID runId);
    }

    /**
     * What one pass did, for the startup log line and for tests.
     *
     * @param pending rows this pass could not finish; they stay registered for a later retry
     */
    public record Report(List<StartedRun> pending, int released, int interrupted, int kept) {
        public Report {
            pending = List.copyOf(pending);
        }
    }

    private final RunFacts facts;
    private final ProcessSupervisor supervisor;

    public StartupReaper(RunFacts facts, ProcessSupervisor supervisor) {
        this.facts = Objects.requireNonNull(facts, "facts");
        this.supervisor = Objects.requireNonNull(supervisor, "supervisor");
    }

    /**
     * The one read of what the previous process left behind. A failure here is a failed startup, not an
     * empty sweep: the caller may not open the queue on "we could not ask".
     */
    public List<StartedRun> inventory() {
        return List.copyOf(facts.started());
    }

    /**
     * One bounded pass over exactly the given rows. Every run is independent: a failure to confirm one
     * never blocks the others, and every run this pass cannot finish is reported back as pending.
     */
    public Report reap(List<StartedRun> runs) {
        int released = 0, interrupted = 0, kept = 0;
        var pending = new ArrayList<StartedRun>();
        for (var run : List.copyOf(runs)) {
            if (run.terminal() && run.stopped()) continue;
            Optional<Boolean> presence = probe(run);
            if (presence.isEmpty()) { kept++; pending.add(run); continue; }
            if (presence.get()) {
                if (!confirmedStop(run)) { kept++; pending.add(run); continue; }
            }
            if (!run.terminal() && facts.interruptAtStartup(run.runId())) interrupted++;
            if (!run.stopped() && facts.recordStopped(run.runId())) released++;
        }
        return new Report(pending, released, interrupted, kept);
    }

    private Optional<Boolean> probe(StartedRun run) {
        try {
            return supervisor.present(run.runId().toString());
        } catch (RuntimeException unprovable) {
            // A query that failed says nothing about the process group; the next sweep asks again.
            return Optional.empty();
        }
    }

    private boolean confirmedStop(StartedRun run) {
        try {
            return supervisor.stop(run.runId().toString()) instanceof StopOutcome.Stopped;
        } catch (RuntimeException unconfirmed) {
            return false;
        }
    }
}
