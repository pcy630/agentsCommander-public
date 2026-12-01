package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record SubmitTaskRequest(String text, List<UUID> attachmentIds, ExecutionConfig execution) {
    public SubmitTaskRequest {
        Objects.requireNonNull(text,"text");
        if(text.isBlank()) throw new IllegalArgumentException("text must not be blank");
        attachmentIds=List.copyOf(attachmentIds);
    }
    /** Compatibility form: a V10 client that sends no execution config. Treated as legacy on replay. */
    public SubmitTaskRequest(String text, List<UUID> attachmentIds) { this(text, attachmentIds, null); }
}
