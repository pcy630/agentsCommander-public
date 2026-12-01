package dev.agentsmaster.adapter_api.driver;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.EofState;
import java.util.Objects;

/**
 * Everything a driver may hand to the executor: one normalized signal, or the transport's own end.
 *
 * <p>The two are deliberately different kinds of fact. A {@link Signal} is something the agent said or
 * did; a {@link Closed} is the stream ending, which the executor turns into the {@link EofState} input of
 * the output-integrity verdict. Neither implies the other: a clean close without a native terminal is an
 * ending whose reason is unknown, and a native terminal without a close still leaves the text suspect.
 */
public sealed interface DriverSignal permits DriverSignal.Signal, DriverSignal.Closed {

    /** One normalized signal, already projected: it never contains the raw vendor frame. */
    record Signal(AgentSignal signal) implements DriverSignal {
        public Signal { Objects.requireNonNull(signal, "signal"); }
    }

    /**
     * The transport reached its end.
     *
     * @param eof what the reader observed: an orderly end, a break, or nothing at all
     */
    record Closed(EofState eof) implements DriverSignal {
        public Closed { Objects.requireNonNull(eof, "eof"); }
    }

    static DriverSignal of(AgentSignal signal) { return new Signal(signal); }

    static DriverSignal closed(EofState eof) { return new Closed(eof); }
}
