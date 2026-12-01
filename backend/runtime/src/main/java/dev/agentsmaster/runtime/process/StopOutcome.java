package dev.agentsmaster.runtime.process;

import java.time.Instant;

/**
 * Verdict of a stop. Sealed so a caller has to answer "I could not confirm it" explicitly instead of
 * reading a failed kill as success.
 */
public sealed interface StopOutcome {

    /** When this verdict was reached. */
    Instant at();

    /** How the process group came down; useful in logs, never a license to claim more than was observed. */
    enum Method { ALREADY_EXITED, TERMINATE, FORCE_KILL, TASKKILL, SYSTEMD_STOP, SYSTEMD_KILL }

    /** The whole tree is confirmed gone. */
    record Stopped(Instant at, Method method) implements StopOutcome {
        public Stopped {
            if (at == null) throw new NullPointerException("at");
            if (method == null) throw new NullPointerException("method");
        }
    }

    /** Something may still be running; the caller must reconcile instead of releasing the slot. */
    record Unconfirmed(Instant at, String reason) implements StopOutcome {
        public Unconfirmed {
            if (at == null) throw new NullPointerException("at");
            if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is required");
        }
    }

    static StopOutcome stopped(Method method) { return new Stopped(Instant.now(), method); }

    static StopOutcome unconfirmed(String reason) { return new Unconfirmed(Instant.now(), reason); }
}
