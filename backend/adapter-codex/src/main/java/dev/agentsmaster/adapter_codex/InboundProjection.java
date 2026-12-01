package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.AgentSignal;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * What one inbound frame is, decided once (design §5.3).
 *
 * <p>Before this class the driver had two outcomes — "published a signal" or "silently nothing" — and the
 * silence was wrong for a native <em>request</em>: the CLI waits for a reply, so an unsupported request id
 * that is simply dropped leaves the turn waiting forever. The distinction matters in both directions:
 *
 * <ul>
 *   <li>an unknown <em>notification</em> (no id) is diagnostics: ignore it, never reply;</li>
 *   <li>an unknown <em>request</em> (id, method this client does not implement) is answered once with
 *       {@code -32601}, keeping the native id type;</li>
 *   <li>a known request whose params cannot be honoured is answered once with {@code -32602};</li>
 *   <li>a question this console can answer is published as a decision.</li>
 * </ul>
 *
 * <p>The native reference stays a {@link JsonNode}: {@code 0} and {@code "0"} are two different requests,
 * and a classifier that stringified them would answer the wrong one.
 */
public final class InboundProjection {

    /** The request methods this client implements; everything else with an id is unsupported. */
    private static final Set<String> KNOWN_REQUESTS = Set.of(
        "item/commandExecution/requestApproval",
        "item/fileChange/requestApproval",
        "item/tool/requestUserInput");

    /** Five outcomes, because "nothing to publish" is not one fact. */
    public sealed interface Outcome permits Signal, Ignored, Unsupported, Invalid, Failed {}

    /** A frame that became a public signal. */
    public record Signal(AgentSignal signal) implements Outcome {}

    /** A frame that carries nothing this console shows and must not be answered. */
    public record Ignored(String reason) implements Outcome {}

    /** A native request this client does not implement: reply {@code -32601} once. */
    public record Unsupported(JsonNode nativeRef, String method) implements Outcome {}

    /** A known native request whose params cannot be honoured: reply {@code -32602} once. */
    public record Invalid(JsonNode nativeRef, String method, String reason) implements Outcome {}

    /**
     * This client failed while projecting a request: reply {@code -32603} once.
     *
     * <p>It is deliberately not {@link Invalid}: telling the CLI its params were wrong when the fault is
     * ours would misreport the cause. The caller is still answered, because a request that produced nothing
     * would otherwise leave the turn waiting for a reply that never comes.
     */
    public record Failed(JsonNode nativeRef, String method, String reason) implements Outcome {}

    private InboundProjection() {}

    /**
     * Classifies one inbound envelope.
     *
     * @param normalize the protocol projection, kept as a parameter so this class stays protocol-agnostic
     *                  and a test can drive it without a driver
     */
    public static Outcome project(JsonNode envelope, Function<JsonNode, Optional<AgentSignal>> normalize) {
        if (envelope == null || !envelope.isObject()) return new Ignored("not an object");
        String method = envelope.path("method").isString() ? envelope.path("method").asString() : "";
        if (method.isEmpty()) return new Ignored("not a method frame");
        JsonNode identifier = envelope.get("id");
        Optional<AgentSignal> signal;
        try {
            signal = normalize.apply(envelope);
        } catch (RuntimeException broken) {
            // Our own projection failed. It is reported as such instead of being disguised as "no signal",
            // and it is never disguised as the CLI's malformed params either.
            if (identifier == null || !(identifier.isString() || identifier.isIntegralNumber()))
                return new Ignored(method + " failed without a caller waiting");
            String reason = broken.getMessage() == null || broken.getMessage().isBlank()
                ? broken.getClass().getSimpleName() : broken.getMessage();
            return new Failed(identifier.deepCopy(), method, reason);
        }
        if (signal.isPresent()) return new Signal(signal.get());
        // No id means no caller is waiting; a notification that produced nothing is diagnostics only.
        if (identifier == null || !(identifier.isString() || identifier.isIntegralNumber()))
            return new Ignored(method + " produced no public signal");
        if (KNOWN_REQUESTS.contains(method))
            return new Invalid(identifier.deepCopy(), method, "the request cannot be represented as one answerable form");
        return new Unsupported(identifier.deepCopy(), method);
    }
}
