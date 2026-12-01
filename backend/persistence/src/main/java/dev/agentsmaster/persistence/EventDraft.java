package dev.agentsmaster.persistence;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record EventDraft(UUID eventId, UUID runtimeId, Long runtimeEpoch, UUID sessionId, UUID taskId, String type, Instant occurredAt, int schemaVersion, String sourceType, JsonNode payload) {
    public EventDraft {
        Objects.requireNonNull(eventId,"eventId");
        Objects.requireNonNull(type,"type");
        Objects.requireNonNull(occurredAt,"occurredAt");
        Objects.requireNonNull(sourceType,"sourceType");
        Objects.requireNonNull(payload,"payload");
        if(type.isBlank() || sourceType.isBlank()) throw new IllegalArgumentException("Event type and source must not be blank");
        if(runtimeEpoch!=null && runtimeEpoch<0) throw new IllegalArgumentException("Runtime epoch must be nonnegative");
        if(schemaVersion!=1) throw new IllegalArgumentException("Unsupported event schema version");
    }
}
