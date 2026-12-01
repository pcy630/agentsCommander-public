package dev.agentsmaster.adapter_api;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * One normalized agent signal: what happened, who asserted it, when, and a bounded structured payload.
 *
 * <p>Payloads are already sanitized projections (they never contain a raw vendor frame), so the
 * executor can persist them without a second vendor-aware policy. Values keep their JSON type: a
 * native request id of numeric {@code 0} stays a number and is not the string {@code "0"}.
 */
public record AgentSignal(AgentSignalType type, SignalOwner owner, Instant occurredAt, JsonNode payload) {
    /** Same ceiling as a persisted event payload; a signal that cannot be persisted is a bug. */
    public static final int MAX_PAYLOAD_BYTES = 32_768;

    public AgentSignal {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(payload, "payload");
        if (!payload.isObject()) throw new IllegalArgumentException("Signal payload must be a JSON object");
        if (payload.toString().getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("Signal payload exceeds " + MAX_PAYLOAD_BYTES + " bytes");
    }
}
