package dev.agentsmaster.runtime.process;

import java.time.Instant;
import java.util.Optional;

/**
 * The original process handle for output-drain-only signals. Process.destroy on Unix closes
 * the parent's pipe read ends; this path must never call it, including force/interrupt cleanup.
 * A signal result is NOT a group-stop or EOF proof.
 */
final class OutputDrainProcess {
    private final Process process;
    private final ProcessHandle handle;
    private final Instant startedAt;

    OutputDrainProcess(Process process) {
        this.process = process;
        ProcessHandle observed = null;
        Instant started = null;
        try {
            var candidate = process.toHandle();
            if (candidate.pid() == process.pid()) {
                observed = candidate;
                started = candidate.info().startInstant().orElse(null);
            }
        } catch (RuntimeException unavailable) {
            // An unsupported/unreadable identity cannot authorize an output-preserving signal.
        }
        handle = observed;
        startedAt = started;
    }

    Optional<ProcessHandle> originalHandle() { return Optional.ofNullable(handle); }

    boolean matchesLiveIdentity() {
        try {
            return process.isAlive() && handle != null && startedAt != null
                && handle.pid() == process.pid() && handle.isAlive()
                && handle.info().startInstant().filter(startedAt::equals).isPresent();
        } catch (RuntimeException unavailable) { return false; }
    }

    boolean signal(boolean force) {
        try {
            if (!process.isAlive()) return true;
            if (!matchesLiveIdentity()) return false;
            // ProcessHandleImpl passes its captured pid/startTime to native destroy0. There is no
            // ProcessImpl.destroy(boolean), and no parent stdout/stderr close on this Java path.
            return force ? handle.destroyForcibly() : handle.destroy();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
