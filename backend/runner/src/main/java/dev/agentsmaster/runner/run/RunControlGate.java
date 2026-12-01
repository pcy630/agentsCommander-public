package dev.agentsmaster.runner.run;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * The one ordering point between launching a claimed run and any state change that must beat it
 * (design §3.2).
 *
 * <p>A fixed number of lock stripes keyed by run id keeps the table bounded: this JVM executes one run
 * per project and a handful globally, so a per-run lock map would only leak entries. The same instance
 * is shared by the dispatcher, the stop service and the journal port, which is what makes "stop first"
 * and "submit first" a real choice instead of two interleaved reads.
 *
 * <p>Only short boundaries belong inside: re-read + send intent + process launch, the re-read before a
 * submit, and terminal writes. A caller must never hold this gate across a whole turn, a supervisor stop
 * budget or a join. Reentrancy is deliberate so a terminal write from a path that already holds the run
 * does not deadlock on itself.
 */
public final class RunControlGate {

    private static final int STRIPES = 64;

    private final ReentrantLock[] locks = new ReentrantLock[STRIPES];

    public RunControlGate() {
        for (int index = 0; index < STRIPES; index++) locks[index] = new ReentrantLock();
    }

    /** Runs {@code action} while holding this run's stripe. */
    public <T> T withRun(UUID runId, Supplier<T> action) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(action, "action");
        var lock = locks[Math.floorMod(runId.hashCode(), STRIPES)];
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /** The run's stripe index; visible so a test can prove two runs do not share a lock by accident. */
    static int stripeOf(UUID runId) {
        return Math.floorMod(runId.hashCode(), STRIPES);
    }

    /** Whether the calling thread currently holds this run's gate; used by proof-only operations. */
    public boolean heldByCurrentThread(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        return locks[Math.floorMod(runId.hashCode(), STRIPES)].isHeldByCurrentThread();
    }
}
