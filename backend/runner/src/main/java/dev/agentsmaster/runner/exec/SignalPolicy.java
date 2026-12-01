package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.RunJournal;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link TaskExecutor.Policy} for frames that a driver already normalized.
 *
 * <p>The executor asks a policy five questions; with a driver in front, all five are answered from the
 * signal type alone. There is no vendor name in this class on purpose — that is the whole point of
 * moving normalization into the driver: a third provider supplies a driver and this policy is untouched.
 *
 * <p>Two facts it deliberately does not derive: a terminal never implies a clean close, and a close never
 * implies an outcome. A terminal sets {@code end_reason}; the {@link EofState} comes only from
 * {@link DriverFrames#CLOSED}; the output verdict is the executor's job.
 */
public final class SignalPolicy implements TaskExecutor.Policy {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<AgentSignalType> TERMINALS =
        Set.of(AgentSignalType.TURN_COMPLETED, AgentSignalType.TURN_FAILED, AgentSignalType.TURN_INTERRUPTED);

    /** The merged text of adjacent deltas is still bounded by the signal's own payload ceiling. */
    private static final int MAX_MERGED_BYTES = AgentSignal.MAX_PAYLOAD_BYTES;

    /**
     * Every delta field that changes what the text means.
     *
     * <p>Ordered so the merged payload keeps a stable key order; the list is also the copy list, so a field
     * added to the allow-list and forgotten here would fail {@code SignalPolicyTest}.
     */
    private static final java.util.List<String> TEXT_MERGE_KEYS =
        java.util.List.of("messageId", "stream", "phase", "mode");

    private static final String MANIFEST_TURN = "manifestTurnId";
    private final boolean managedResult;

    public SignalPolicy() { this(false); }

    public SignalPolicy(boolean managedResult) { this.managedResult = managedResult; }

    @Override public boolean accept(RawAgentEvent frame) { return true; }

    @Override public boolean terminal(RawAgentEvent frame) {
        return type(frame).map(TERMINALS::contains).orElse(false);
    }

    @Override public boolean endOfStream(RawAgentEvent frame) {
        return DriverFrames.CLOSED.equals(frame.sourceType());
    }

    @Override public boolean decision(RawAgentEvent frame) {
        return type(frame).filter(AgentSignalType.DECISION_REQUEST::equals).isPresent();
    }

    /**
     * Merges two adjacent text deltas of the same message and the same meaning, and nothing else.
     *
     * <p>Adjacent deltas are the only pair whose merge cannot change meaning: a terminal, a decision or a
     * tool activity carries an identity that would be lost, so they are never merged and therefore can
     * never be squeezed out by a text flood.
     *
     * <p>"The same meaning" is the whole key, not just the identity: {@code messageId}, {@code stream},
     * {@code phase} and {@code mode} must all agree. A merge across a phase boundary would file the tail of
     * a commentary paragraph under {@code final_answer} (or the reverse), and a merge across {@code mode}
     * would turn a text-free {@code metadata} update (which only classifies its message) into appended text
     * it never carried — both are exactly the kind of loss this class exists to prevent. Fields are copied
     * with the text so a merged delta carries every key its parts did.
     */
    @Override public RawAgentEvent merge(RawAgentEvent tail, RawAgentEvent incoming) {
        if (!AgentSignalType.TEXT_DELTA.name().equals(tail.sourceType())
            || !tail.sourceType().equals(incoming.sourceType())) return null;
        JsonNode left = tail.payload(), right = incoming.payload();
        if (!left.path("text").isString() || !right.path("text").isString()) return null;
        for (String key : TEXT_MERGE_KEYS) if (!sameText(left, right, key)) return null;
        if (managedResult && !sameText(left, right, MANIFEST_TURN)) return null;
        var merged = JSON.createObjectNode().put("text", left.path("text").asString() + right.path("text").asString());
        for (String key : TEXT_MERGE_KEYS) {
            if (left.has(key)) merged.set(key, left.get(key).deepCopy());
        }
        if (managedResult && left.has(MANIFEST_TURN)) merged.set(MANIFEST_TURN, left.get(MANIFEST_TURN).deepCopy());
        if (merged.toString().getBytes(StandardCharsets.UTF_8).length > MAX_MERGED_BYTES) return null;
        return new RawAgentEvent(tail.runtimeId(), tail.epoch(), tail.nativeSessionId(), tail.nativeTurnId(),
            tail.sourceType(), incoming.occurredAt(), merged);
    }

    @Override public Optional<RunJournal.EventDraft> normalize(RawAgentEvent frame) {
        var signal = type(frame);
        if (signal.isEmpty()) return Optional.empty();
        String eventType = SignalEventTypes.eventType(signal.get());
        JsonNode payload = project(eventType, frame.payload());
        return Optional.of(new RunJournal.EventDraft(eventId(frame, eventType), eventType, frame.occurredAt(), payload));
    }

    @Override public Optional<RunEndReason> endReason(RawAgentEvent frame) {
        return type(frame).flatMap(signal -> switch (signal) {
            case TURN_COMPLETED -> Optional.of(RunEndReason.COMPLETED);
            case TURN_FAILED -> Optional.of(RunEndReason.FAILED);
            case TURN_INTERRUPTED -> Optional.of(RunEndReason.INTERRUPTED);
            default -> Optional.empty();
        });
    }

    @Override public String nativeOutcome(RawAgentEvent frame) {
        JsonNode detail = frame.payload().get("detail");
        return detail != null && detail.isString() && !detail.asString().isBlank() ? detail.asString() : null;
    }

    @Override public EofState eofState(RawAgentEvent frame) {
        // A missing or unrecognised value is UNKNOWN, never CLEAN: the absence of an observation is not
        // an observation of a clean end.
        return EofState.parse(frame.payload().path("eofState").asString(null));
    }

    private static Optional<AgentSignalType> type(RawAgentEvent frame) {
        try {
            return Optional.of(AgentSignalType.valueOf(frame.sourceType()));
        } catch (IllegalArgumentException notASignal) {
            return Optional.empty();
        }
    }

    /**
     * Keeps the declared fields and drops everything else.
     *
     * <p>A signal payload is already a projection, so this is a wall against future drivers rather than a
     * filter for today's: a field that is not declared for the event type cannot reach the event table.
     */
    private JsonNode project(String eventType, JsonNode payload) {
        var safe = JSON.createObjectNode();
        for (String field : SignalEventTypes.fields(eventType).stream().sorted().toList()) {
            JsonNode value = payload.get(field);
            if (value == null || value.isNull()) continue;
            if (SignalEventTypes.structured(field)) {
                // A structured field keeps the shape the protocol used: a native reference of numeric 0
                // must stay the number 0, because the string "0" is a different request.
                safe.set(field, value.deepCopy());
            } else if (value.isString() || value.isIntegralNumber() || value.isBoolean()) {
                safe.set(field, value.deepCopy());
            }
        }
        if (safe.toString().getBytes(StandardCharsets.UTF_8).length > AgentSignal.MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("Projected payload exceeds the event payload ceiling");
        if (managedResult && (SignalEventTypes.TEXT_DELTA.equals(eventType) || SignalEventTypes.TURN_STARTED.equals(eventType))) {
            JsonNode turn = payload.path(MANIFEST_TURN);
            if (turn.isString() && !turn.asString().isBlank() && turn.asString().length() <= 200) {
                safe.set(MANIFEST_TURN, turn);
                if (safe.toString().getBytes(StandardCharsets.UTF_8).length > AgentSignal.MAX_PAYLOAD_BYTES)
                    safe.remove(MANIFEST_TURN);
            }
        }
        return safe;
    }

    /**
     * A frame's identity, derived from the frame itself.
     *
     * <p>Deriving it (rather than randomising) means a native frame that a protocol re-delivers is
     * recognised by {@code RunJournal} as the same event instead of appearing twice in the timeline.
     */
    private static UUID eventId(RawAgentEvent frame, String eventType) {
        String identity = frame.runtimeId() + "|" + eventType + "|" + frame.occurredAt() + "|" + frame.payload();
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean sameText(JsonNode left, JsonNode right, String field) {
        JsonNode a = left.get(field), b = right.get(field);
        if (a == null && b == null) return true;
        return a != null && b != null && a.equals(b);
    }
}
