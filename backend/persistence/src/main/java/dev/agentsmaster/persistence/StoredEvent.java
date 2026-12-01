package dev.agentsmaster.persistence;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record StoredEvent(long seq, EventDraft event) {
    public StoredEvent {
        Objects.requireNonNull(event,"event");
        if(seq<0) throw new IllegalArgumentException("Cursor must be nonnegative");
    }
}
