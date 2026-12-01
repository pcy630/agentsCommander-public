package dev.agentsmaster.runtime.process;

import dev.agentsmaster.runtime.RuntimeIo;
import java.util.regex.Pattern;

/**
 * Owns the OS-level lifetime of one run, independent of the protocol spoken over its pipes.
 *
 * <p>Implementations differ only in how the process group is created and stopped (a systemd user unit
 * versus a plain child process). None of them interprets the protocol, writes the database, or decides
 * that a run has logically ended: a supervisor reports {@link EndFacts} and nothing else.
 */
public interface ProcessSupervisor {

    /**
     * Submits a run. A returned handle means the launch was accepted, not that the workload is healthy:
     * a launcher may exit non-zero long after its unit started, so no implementation derives a startup
     * verdict from a launcher exit code. Callers confirm readiness by handshaking over {@link RuntimeIo}
     * or by looking the unit up.
     *
     * <p>Every other failure leaves the question "does a process exist?" open, and a caller must then
     * require a confirmed stop. The single exception is {@link LaunchRefusedException}: an implementation
     * throws it only when it proved nothing was handed to the OS, which is what lets the caller settle the
     * run and release its claimed slot without a handle. Implementations must keep that distinction exact
     * — a failure after a possible spawn is never a refusal.
     */
    RunHandle launch(String runId, LaunchSpec spec);

    /**
     * Reserve this exact invocation BEFORE an asynchronous launch worker can start. Implementations
     * retaining a possible OS creation return a single-use call; pending/ambiguous calls must not
     * report stopped or be released. The default supplies no such ownership protocol.
     * Existing ordinary synchronous callers continue to use launch.
     */
    default java.util.function.Supplier<RunHandle> prepareLaunch(String runId, LaunchSpec spec) {
        throw new UnsupportedOperationException("Pending launch ownership is not supported");
    }

    /**
     * Stops the run together with everything it spawned. Confirmation requires the whole tree to be gone,
     * not just the process the supervisor started; whatever cannot be confirmed within the spec's stop
     * timeout is reported as {@link StopOutcome.Unconfirmed} rather than claimed as stopped.
     */
    StopOutcome stop(String runId);

    /**
     * Stop for a caller that still owns an output reader. The default preserves the existing stop
     * semantics and does not certify EOF. Supervisors owning launcher read ends override this so
     * they are not closed before the caller's bounded drain.
     */
    default StopOutcome stopForOutputDrain(String runId) { return stop(runId); }

    enum OutputFinalization { NOT_REQUIRED, COMPLETED, UNKNOWN }

    /**
     * Called after bounded drain and driver transport close, including failed/abandoned drains.
     * NOT_REQUIRED means this implementation has no additional deferred launcher cleanup; it is
     * neither an EOF observation nor a stop proof. UNKNOWN retains supervision for stop-only retry.
     */
    default OutputFinalization finishOutputDrain(String runId, java.time.Duration budget) {
        return OutputFinalization.NOT_REQUIRED;
    }

    /** Facts observed about the run, or {@link EndFacts#unknown()} when this supervisor never saw it. */
    EndFacts endFacts(String runId);

    /**
     * The pipes of a run this supervisor started, already attached.
     *
     * <p>The process group and therefore its streams belong to the supervisor; a driver only ever receives
     * pipes that are already connected, so it cannot open a second process for the same run. A supervisor
     * that has no way to hand out the streams must say so by failing here: returning {@code null} would turn
     * a missing implementation into a null-pointer failure in the protocol layer, far from its cause.
     */
    default RuntimeIo io(String runId) {
        throw new UnsupportedOperationException("this supervisor cannot hand out the run's pipes: " + runId);
    }

    /**
     * Whether the run's process group still exists.
     *
     * @return {@code TRUE} present, {@code FALSE} provably gone, {@code EMPTY} when this supervisor cannot
     *     prove either — a run launched by a previous JVM, or a query that failed. The startup sweep
     *     treats {@code EMPTY} as "leave it for the next pass", so the default is the safe answer for any
     *     supervisor that has no way to look a run up.
     */
    default java.util.Optional<Boolean> present(String runId) { return java.util.Optional.empty(); }

    /**
     * Forgets everything this supervisor recorded about a run.
     *
     * <p>Call it only after the group is proven gone: what is released is the per-run bookkeeping, not a
     * fact. A long-lived JVM would otherwise keep one record per run it ever executed, and the next
     * question about that run would be answered from a record instead of from the host.
     */
    default void release(String runId) {}

    /**
     * The explicitly named entry accepted for this run, if its observed file identity still agrees.
     * A preflight lookup, interpreter/helper PID, or configured bare command is not such a fact.
     * This neither reports readiness nor substitutes for whole-group stop confirmation.
     */
    default java.util.Optional<LaunchEntry> startedEntry(String runId) { return java.util.Optional.empty(); }

    /**
     * Unit name for a run. It is the DB-visible key and the systemd unit name, so it is derived from the
     * run id and always validated here instead of being formatted at a call site.
     */
    static String unitName(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches())
            throw new IllegalArgumentException("runId must match " + RUN_ID.pattern());
        return "agentsmaster-run-" + runId;
    }

    /** Bounded pattern: no path separators, whitespace or control characters reach an argv or a unit name. */
    Pattern RUN_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
}
