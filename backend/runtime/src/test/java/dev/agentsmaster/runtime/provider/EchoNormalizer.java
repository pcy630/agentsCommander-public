package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.Normalizer;
import dev.agentsmaster.adapter_api.SignalOwner;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A third protocol, invented for the T4.3 drill: one frame in, one normalized signal out.
 *
 * <p>It is deliberately dumb. The point of the drill is not that an echo CLI is useful, it is that
 * adding a provider needs <em>this file and nothing else in the shared core</em>: no change to
 * {@code TaskExecutor}, {@code DecisionRepository}, {@code RunJournal} or the queue. The frame grammar
 * below is the whole vendor surface:
 *
 * <pre>
 * {"kind":"turn/opened","turnId":"t-1"}                 -&gt; TURN_STARTED      {nativeTurnId}
 * {"kind":"text","delta":"hi"}                          -&gt; TEXT_DELTA       {text}
 * {"kind":"tool","toolId":"t","phase":"start|end"}      -&gt; TOOL_ACTIVITY    {toolId, phase}
 * {"kind":"ask","id":0,"options":["allow_once"]}        -&gt; DECISION_REQUEST {nativeRef:{id:0}, kind:"approval"}
 * {"kind":"progress","tokens":12}                       -&gt; PROGRESS         {tokens}
 * {"kind":"done"}                                       -&gt; TURN_COMPLETED
 * {"kind":"failed","reason":"boom"}                     -&gt; TURN_FAILED      {reason}
 * {"kind":"cancelled"}                                  -&gt; TURN_INTERRUPTED
 * {"kind":"reasoning","text":"..."}                     -&gt; dropped("not-output", false)
 * anything else                                         -&gt; dropped("unsupported-frame", true)
 * </pre>
 *
 * <p>Two rules the fixture exists to demonstrate. A frame that is understood but is not public output
 * (reasoning) is dropped with {@code vendorUnknown=false}: it is not a hole in the transcript. A frame
 * the protocol does not know is dropped with {@code vendorUnknown=true}: it is diagnostics, never a
 * {@code GAP}. Neither is ever reported as an "unknown signal with a gap".
 */
public final class EchoNormalizer implements Normalizer {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Clock clock;

    public EchoNormalizer(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override public Result take(JsonNode frame) {
        if (frame == null || !frame.isObject()) return Normalizer.dropped("malformed-frame", true);
        String kind = frame.path("kind").asString("");
        Instant at = clock.instant();
        return switch (kind) {
            case "turn/opened" -> mapped(AgentSignalType.TURN_STARTED, at,
                JSON.createObjectNode().put("nativeTurnId", frame.path("turnId").asString("")));
            case "text" -> mapped(AgentSignalType.TEXT_DELTA, at,
                JSON.createObjectNode().put("text", frame.path("delta").asString("")));
            case "tool" -> mapped(AgentSignalType.TOOL_ACTIVITY, at,
                JSON.createObjectNode()
                    .put("toolId", frame.path("toolId").asString(""))
                    .put("phase", frame.path("phase").asString("")));
            case "ask" -> decision(at, frame);
            case "progress" -> mapped(AgentSignalType.PROGRESS, at,
                JSON.createObjectNode().put("tokens", frame.path("tokens").asLong(0L)));
            case "done" -> mapped(AgentSignalType.TURN_COMPLETED, at, JSON.createObjectNode());
            case "failed" -> mapped(AgentSignalType.TURN_FAILED, at,
                JSON.createObjectNode().put("reason", frame.path("reason").asString("")));
            case "cancelled" -> mapped(AgentSignalType.TURN_INTERRUPTED, at, JSON.createObjectNode());
            case "reasoning" -> Normalizer.dropped("not-output", false);
            default -> Normalizer.dropped("unsupported-frame", true);
        };
    }

    /**
     * A decision keeps the native reference as JSON: the fixture's id is the number {@code 0}, and {@code 0}
     * must not become the string {@code "0"} on the way to the decision table.
     */
    private Result decision(Instant at, JsonNode frame) {
        ObjectNode nativeRef = JSON.createObjectNode();
        JsonNode id = frame.get("id");
        if (id != null) nativeRef.set("id", id);
        ObjectNode payload = JSON.createObjectNode();
        payload.set("nativeRef", nativeRef);
        payload.put("kind", "approval");
        var options = JSON.createArrayNode();
        for (JsonNode option : frame.path("options")) options.add(option.asString(""));
        payload.set("optionKinds", options);
        return mapped(AgentSignalType.DECISION_REQUEST, at, payload);
    }

    private static Result mapped(AgentSignalType type, Instant at, ObjectNode payload) {
        return Normalizer.mapped(new AgentSignal(type, SignalOwner.DRIVER, at, payload));
    }
}
