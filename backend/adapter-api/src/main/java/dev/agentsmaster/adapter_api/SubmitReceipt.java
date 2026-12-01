package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record SubmitReceipt(UUID taskId, UUID commandId, TaskState state) {
    public SubmitReceipt {
        Objects.requireNonNull(taskId,"taskId");
        Objects.requireNonNull(commandId,"commandId");
        Objects.requireNonNull(state,"state");
    }
}
