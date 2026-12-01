package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record RawAgentEvent(UUID runtimeId, long epoch, String nativeSessionId, String nativeTurnId, String sourceType, Instant occurredAt, JsonNode payload) {
    public RawAgentEvent {
        Objects.requireNonNull(runtimeId,"runtimeId");
        Objects.requireNonNull(sourceType,"sourceType");
        if(sourceType.isBlank()) throw new IllegalArgumentException("sourceType must not be blank");
        Objects.requireNonNull(occurredAt,"occurredAt");
        Objects.requireNonNull(payload,"payload");
        if(epoch<0) throw new IllegalArgumentException("Epoch must be nonnegative");
    }
}
