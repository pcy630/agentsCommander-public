package dev.agentsmaster.persistence;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record EventScope(UUID actorId, UUID sessionId) {
    public EventScope {
        Objects.requireNonNull(actorId,"actorId");
    }
}
