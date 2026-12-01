package dev.agentsmaster.persistence;

import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;
/** Structured, bounded projections only. Provider/raw payloads have no persistence path. */
public final class EventPayloadPolicy {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, Set<String>> FIELDS = Map.of(
        "task.queued", Set.of("commandId", "state"),
        "command.queued", Set.of("commandId", "operation", "status"),
        "request.state", Set.of("requestId", "commandId", "status"),
        "command.state", Set.of("commandId", "operation", "status", "detail"),
        "task.state", Set.of("state", "version", "nativeThreadId", "nativeTurnId", "detail", "correlationId"),
        "tool.activity", Set.of("itemId", "kind", "text"),
        "output.delta", Set.of("text", "stream", "messageId"),
        "output.message.started", Set.of("messageId", "stream"),
        "output.message.completed", Set.of("messageId", "stream"),
        "output.gap", Set.of("reason", "droppedEvents"));
    private EventPayloadPolicy() {}
    public static EventDraft sanitize(EventDraft event) {
        var allowed = FIELDS.get(event.type());
        if (allowed == null || !Set.of("server", "adapter", "runtime").contains(event.sourceType()) || !event.payload().isObject())
            throw new IllegalArgumentException("Unsupported event projection");
        var safe = JSON.createObjectNode();
        // Stable across JVM restarts: Set iteration order is intentionally unspecified.
        for (String name : allowed.stream().sorted().toList()) {
            var value = event.payload().get(name);
            if (value != null && (value.isString() || value.isIntegralNumber() || value.isBoolean())) safe.set(name, value.deepCopy());
        }
        if (JSON.writeValueAsBytes(safe).length > 32768) throw new IllegalArgumentException("Event payload exceeds limit");
        return new EventDraft(event.eventId(), event.runtimeId(), event.runtimeEpoch(), event.sessionId(), event.taskId(), event.type(), event.occurredAt(), event.schemaVersion(), event.sourceType(), safe);
    }
}
