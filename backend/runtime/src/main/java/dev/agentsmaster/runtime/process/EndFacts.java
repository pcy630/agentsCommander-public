package dev.agentsmaster.runtime.process;

import dev.agentsmaster.adapter_api.EofState;
import java.time.Instant;

/**
 * What a supervisor observed about a finished run. Scalars only, so the end of a run carries no transport,
 * no JSON shape and no scheduler reference into the layers above.
 *
 * <p>Null always means "not observed" and is deliberately distinct from a real zero: {@code exitCode == 0}
 * is a successful exit, {@code exitCode == null} is a run whose exit nobody saw. The same holds for every
 * other field — nothing here is defaulted to a plausible-looking value.
 *
 * <p>{@code eof} is the third state of that rule: a supervisor watches the process, not the protocol
 * stream, so it reports {@code null} rather than guessing {@link EofState#UNKNOWN} or, worse,
 * {@link EofState#CLEAN}. Naming the signal of a killed unit is still nobody's job here.
 */
public record EndFacts(Integer exitCode, String signal, EofState eof, String stderrTail,
                       Instant startedAt, Instant endedAt) {

    /** Bounded so a chatty failure cannot turn a fact record into an unbounded buffer. */
    public static final int STDERR_TAIL_LIMIT = 4_096;

    public EndFacts {
        if (stderrTail != null && stderrTail.length() > STDERR_TAIL_LIMIT)
            throw new IllegalArgumentException("stderrTail must be at most " + STDERR_TAIL_LIMIT + " chars");
    }

    /** Facts about a run this supervisor never observed: every field unknown, no field zeroed. */
    public static EndFacts unknown() { return new EndFacts(null, null, null, null, null, null); }
}
