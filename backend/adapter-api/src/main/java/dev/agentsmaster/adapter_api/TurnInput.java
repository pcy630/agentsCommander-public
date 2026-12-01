package dev.agentsmaster.adapter_api;

import java.util.*;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import dev.agentsmaster.domain.TaskState;
public record TurnInput(UUID taskId, String nativeSessionId, String text, List<TextAttachment> attachments, String model, JsonNode sandboxPolicy) {
    public TurnInput {
        Objects.requireNonNull(taskId,"taskId");
        Objects.requireNonNull(nativeSessionId,"nativeSessionId");
        if(nativeSessionId.isBlank()) throw new IllegalArgumentException("nativeSessionId must not be blank");
        Objects.requireNonNull(text,"text");
        if(text.isBlank()) throw new IllegalArgumentException("text must not be blank");
        attachments=List.copyOf(attachments);
    }
    /** Compatibility form: a legacy turn carries no explicit model or sandbox policy. */
    public TurnInput(UUID taskId, String nativeSessionId, String text, List<TextAttachment> attachments) { this(taskId, nativeSessionId, text, attachments, null, null); }
}
