package dev.agentsmaster.adapter_api;

import tools.jackson.databind.JsonNode;

/**
 * Turns one native protocol frame into either a normalized signal or an explicit drop.
 *
 * <p>A provider implements this and nothing else about persistence: no database, no event draft, no
 * knowledge of another vendor. Implementations must never answer "unknown" with a gap — an
 * unrecognized vendor frame is {@link Dropped} with {@code vendorUnknown=true}, which the executor
 * records as diagnostics and never as missing output.
 */
@FunctionalInterface
public interface Normalizer {
    Result take(JsonNode frame);

    /** The total result of normalization; every frame ends in exactly one of these. */
    sealed interface Result permits Mapped, Dropped {}

    static Result mapped(AgentSignal signal) { return new Mapped(signal); }

    /** @param reason a short machine-readable cause; @param vendorUnknown true when the frame itself is unknown */
    static Result dropped(String reason, boolean vendorUnknown) { return new Dropped(reason, vendorUnknown); }
}
