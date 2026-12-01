package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignalType;
import java.util.Map;
import java.util.Set;

/**
 * The one place where a normalized signal becomes a persisted event type.
 *
 * <p>The mapping is total in both directions: every {@link AgentSignalType} has exactly one event type
 * and nothing else may be written, so a new signal kind cannot silently land in the database under an
 * invented name. {@code SignalEventTypesTest} enforces the 8-to-8 alignment — one type added on either
 * side without the other fails the build.
 *
 * <p>{@link #fields} is the payload allow-list, not a suggestion: a signal payload is already a bounded
 * projection, and persisting only the named scalars keeps a future driver from smuggling a raw frame into
 * the event table. {@code run.decision} is the one type that carries structured JSON ({@code nativeRef},
 * {@code options}) because a decision's identity is its typed native reference.
 */
public final class SignalEventTypes {

    public static final String TURN_STARTED = "run.turn.started";
    public static final String TEXT_DELTA = "run.text.delta";
    public static final String TOOL_ACTIVITY = "run.tool";
    public static final String DECISION_REQUEST = "run.decision";
    public static final String TURN_COMPLETED = "run.turn.completed";
    public static final String TURN_FAILED = "run.turn.failed";
    public static final String TURN_INTERRUPTED = "run.turn.interrupted";
    public static final String PROGRESS = "run.progress";

    private static final Map<AgentSignalType, String> TYPES = Map.of(
        AgentSignalType.TURN_STARTED, TURN_STARTED,
        AgentSignalType.TEXT_DELTA, TEXT_DELTA,
        AgentSignalType.TOOL_ACTIVITY, TOOL_ACTIVITY,
        AgentSignalType.DECISION_REQUEST, DECISION_REQUEST,
        AgentSignalType.TURN_COMPLETED, TURN_COMPLETED,
        AgentSignalType.TURN_FAILED, TURN_FAILED,
        AgentSignalType.TURN_INTERRUPTED, TURN_INTERRUPTED,
        AgentSignalType.PROGRESS, PROGRESS);

    private static final Map<String, Set<String>> FIELDS = Map.of(
        TURN_STARTED, Set.of("nativeThreadId", "nativeTurnId", "correlationId", "source"),
        TEXT_DELTA, Set.of("text", "messageId", "stream", "phase", "mode"),
        TOOL_ACTIVITY, Set.of("itemId", "kind", "text", "lifecycle", "outcome", "nativeStatus"),
        DECISION_REQUEST, Set.of("kind", "question", "options", "questions", "nativeRef"),
        TURN_COMPLETED, Set.of("nativeTurnId", "correlationId", "detail"),
        TURN_FAILED, Set.of("nativeTurnId", "correlationId", "detail"),
        TURN_INTERRUPTED, Set.of("nativeTurnId", "correlationId", "detail"),
        PROGRESS, Set.of("phase", "detail", "usage"));

    /** Structured fields that stay JSON instead of being flattened to one scalar. */
    private static final Set<String> STRUCTURED = Set.of("options", "questions", "nativeRef", "usage");

    private SignalEventTypes() {}

    /** @throws IllegalArgumentException when a signal type has no event type, which is a programming error */
    public static String eventType(AgentSignalType type) {
        String eventType = TYPES.get(type);
        if (eventType == null) throw new IllegalArgumentException("No event type for signal " + type);
        return eventType;
    }

    public static Set<String> fields(String eventType) {
        Set<String> allowed = FIELDS.get(eventType);
        if (allowed == null) throw new IllegalArgumentException("Unknown run event type " + eventType);
        return allowed;
    }

    public static boolean structured(String field) { return STRUCTURED.contains(field); }

    public static Set<String> allEventTypes() { return Set.copyOf(FIELDS.keySet()); }
}
