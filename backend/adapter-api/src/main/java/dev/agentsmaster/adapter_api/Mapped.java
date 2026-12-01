package dev.agentsmaster.adapter_api;

import java.util.Objects;

/** A frame that carried a known signal. */
public record Mapped(AgentSignal signal) implements Normalizer.Result {
    public Mapped { Objects.requireNonNull(signal, "signal"); }
}
