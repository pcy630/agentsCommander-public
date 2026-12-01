package dev.agentsmaster.adapter_api;

import java.util.Objects;

/**
 * The protocol-agnostic terminal of one dispatched turn. A transport that has no Codex-style
 * {@code turn/completed} wire method reports its own terminal here instead of inventing a Codex
 * method name; the correlation always comes from a {@link TurnIdentity} produced when the turn was
 * admitted, so a terminal can never be attached to a turn that was never admitted.
 *
 * <p>{@code Outcome} is fixed to four values and never fabricates a native cause. A denied approval is
 * {@code FAILED} with its own bounded reason; a client cancellation is {@code CANCELLED} and belongs to
 * the cancellation coordinator; an unknown stop reason, a missing result or an EOF is {@code UNKNOWN}
 * and belongs to reconciliation. {@code nativeReason} is an optional, bounded, non-native token.</p>
 */
public record TurnCompletion(TurnIdentity identity, Outcome outcome, String nativeReason) {
    public enum Outcome { SUCCEEDED, FAILED, CANCELLED, UNKNOWN }

    /** Bounded so a terminal can never carry an unbounded native string into persistence or a UI. */
    public static final int MAX_REASON_CHARS = 200;

    public TurnCompletion {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(outcome, "outcome");
        if (nativeReason == null || nativeReason.isBlank()) {
            nativeReason = null;
        } else {
            if (nativeReason.indexOf('\0') >= 0) throw new IllegalArgumentException("nativeReason must not contain NUL");
            if (nativeReason.length() > MAX_REASON_CHARS) nativeReason = nativeReason.substring(0, MAX_REASON_CHARS);
        }
    }

    /** Only a successful turn may advance a task to success; every other outcome needs coordination. */
    public boolean succeeded() {
        return outcome == Outcome.SUCCEEDED;
    }
}
