package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record CommandReceipt(UUID commandId, String status) {
    public CommandReceipt {
        Objects.requireNonNull(commandId,"commandId");
        Objects.requireNonNull(status,"status");
        if(status.isBlank()) throw new IllegalArgumentException("status must not be blank");
    }
}
