package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record Capabilities(Map<Capability, Support> entries) {
    public Capabilities {
        Objects.requireNonNull(entries,"entries");
        entries=Map.copyOf(entries);
    }
}
