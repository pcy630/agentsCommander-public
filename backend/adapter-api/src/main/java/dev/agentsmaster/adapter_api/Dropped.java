package dev.agentsmaster.adapter_api;

import java.util.Objects;

/**
 * A frame that produced no signal, with the reason stated.
 *
 * <p>{@code vendorUnknown} separates the two cases that must never be confused: an unknown vendor frame
 * (diagnostic only — unknown notification, unsupported extension) versus a frame we understood and
 * deliberately ignored. Neither is an output gap: {@code GAP} is set only by {@code truncated},
 * {@code eofState} or {@code droppedFrames}, so a chatty vendor can never make a run look lossy.
 */
public record Dropped(String reason, boolean vendorUnknown) implements Normalizer.Result {
    public Dropped {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) throw new IllegalArgumentException("Drop reason must not be blank");
    }
}
