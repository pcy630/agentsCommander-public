package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.Capability;
import dev.agentsmaster.adapter_api.CapabilitySupport;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Everything this adapter knows about the pinned DeepSeek Harness ACP dialect, and nothing about its own
 * state.
 *
 * <p>All facts here were measured against {@code @deepseek-ai/dsh@0.2.1-rc.5} over real stdio with no
 * prompt (design record {@code docs/superpowers/records/2026-10-31-dsh-protocol-baseline.md}). Three of
 * them shape this class:
 *
 * <ul>
 *   <li><b>The model option value is an opaque route token.</b> DSH publishes
 *       {@code JSON.stringify([provider, model])} as the selectable {@code model} value and offers them as
 *       provider groups. A client that split or rebuilt the token would address a different route, so the
 *       value travels verbatim and the group names are only labels.</li>
 *   <li><b>Thinking effort is its own option</b> ({@code id=reasoning_effort}, {@code category=thought_level})
 *       whose {@code ""} value means "provider default" and exists only when the current model offers it.
 *       {@code ""} is therefore a real token here, never a synonym for null.</li>
 *   <li><b>There is no approval, sandbox or mode surface.</b> {@code session/new} accepts only
 *       {@code cwd} and {@code mcpServers}, and no receipt reports a mode — so this adapter declares no
 *       product approval mode and never claims to have observed one.</li>
 * </ul>
 */
public final class DshProfile {

    public static final String PROVIDER_ID = "dsh";
    public static final String DISPLAY_NAME = "DeepSeek Harness";
    /** The pinned ACP dialect; the agent answers {@code protocolVersion: 1} on the wire. */
    public static final String PROTOCOL = "acp-1.4";
    public static final int PROTOCOL_VERSION = 1;

    /** System property first, then environment, so a test never has to modify the machine's PATH. */
    public static final String EXECUTABLE_KEY = "AGENTSMASTER_DSH_EXECUTABLE";
    public static final String DEFAULT_EXECUTABLE = "dsh";
    /** The launcher's own profile: the automation-only ACP stdio surface. */
    public static final List<String> LAUNCH_ARGUMENTS = List.of("--profile", "acp");

    static final String CLIENT_NAME = "agentsMaster";
    static final String CLIENT_VERSION = "0.1.0";
    /** A bounded polite stop; the supervisor owns the hard kill. */
    static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);
    static final int MAX_FIELD_CHARS = 200;

    /** The ACP config ids this dialect publishes. */
    static final String MODEL_OPTION = "model";
    static final String REASONING_OPTION = "reasoning_effort";
    /** The category DSH tags the effort option with; the id is what is sent back. */
    static final String THOUGHT_CATEGORY = "thought_level";

    private static final String REJECT_ONCE = "reject_once";
    private static final String REJECT_ALWAYS = "reject_always";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Clock clock;

    public DshProfile() { this(Clock.systemUTC()); }

    public DshProfile(Clock clock) {
        if (clock == null) throw new IllegalArgumentException("clock is required");
        this.clock = clock;
    }

    /**
     * The descriptor: no product approval mode, no native template, and a capability declaration whose
     * scope is the pinned version.
     *
     * <p>Nothing about output, tools or usage is declared {@code SUPPORTED}: those need a real model task,
     * which this baseline does not include. A capability the map omits is unknown to the console, and a
     * console must render it as such.
     */
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(PROVIDER_ID, DISPLAY_NAME, PROTOCOL, executable(),
            List.of(), null, capabilities(), "0.2.1-rc.5");
    }

    /** The capability declaration for this baseline, keyed by the shared vocabulary. */
    public static Map<Capability, CapabilitySupport> capabilities() {
        Map<Capability, CapabilitySupport> declared = new EnumMap<>(Capability.class);
        declared.put(Capability.RESUME, new CapabilitySupport(CapabilitySupport.Support.SUPPORTED,
            "session/resume over a real CLI without a prompt; the same cwd and a persisted session are required"));
        declared.put(Capability.USER_INPUT, CapabilitySupport.of(CapabilitySupport.Support.UNSUPPORTED));
        declared.put(Capability.HISTORY_REPLAY, new CapabilitySupport(CapabilitySupport.Support.UNSUPPORTED,
            "the pinned ACP profile implements no session/load and replays no transcript"));
        declared.put(Capability.ATTACHMENTS, new CapabilitySupport(CapabilitySupport.Support.UNSUPPORTED,
            "promptCapabilities.image is false on this route (no verified image-capable route) and audio is not offered"));
        declared.put(Capability.MESSAGE_STREAM, unverified("committed assistant chunks are in the pinned bridge; no real-model run yet"));
        declared.put(Capability.REASONING_PUBLIC, unverified("thought chunks are projected by the pinned bridge; no real-model run yet"));
        declared.put(Capability.TOOL_EVENTS, unverified("generic tool lifecycle is projected by the pinned bridge; no real-model run yet"));
        declared.put(Capability.APPROVAL, new CapabilitySupport(CapabilitySupport.Support.UNVERIFIED,
            "native reject-once (numeric RPC id 0, with a preceding bash tool-call summary) was observed on the real CLI; "
                + "allow-once and this adapter's permission round trip are not verified"));
        declared.put(Capability.INTERRUPT_NATIVE, unverified("session/cancel is accepted without an in-flight prompt; a running turn was not cancelled"));
        declared.put(Capability.USAGE, unverified("usage_update exists in the pinned bridge; no real-model run yet"));
        return Map.copyOf(declared);
    }

    private static CapabilitySupport unverified(String detail) {
        return new CapabilitySupport(CapabilitySupport.Support.UNVERIFIED, detail);
    }

    /** The executable: operator override first, the bare command last, resolved per launch. */
    public static String executable() {
        String configured = System.getProperty(EXECUTABLE_KEY);
        if (configured == null || configured.isBlank()) configured = System.getenv(EXECUTABLE_KEY);
        return configured == null || configured.isBlank() ? DEFAULT_EXECUTABLE : configured.trim();
    }

    /**
     * The exact launch: an argv array, never a shell string.
     *
     * <p>No approval or sandbox switch is added: this dialect has none, and substituting an environment
     * variable the deployment happens to read would turn an unverified composition detail into a policy
     * this client claims to set.
     */
    public LaunchSpec launchSpec(LaunchRequest request) {
        if (request == null) throw new IllegalArgumentException("A launch request is required");
        return new LaunchSpec(executable(), LAUNCH_ARGUMENTS, request.workingDirectory(),
            request.environment(), STOP_TIMEOUT);
    }

    /**
     * {@code initialize} params: this client serves no filesystem and no terminal requests.
     *
     * <p>Both are declared {@code false} rather than omitted, exactly as the pinned ACP schema expects, so
     * the agent never waits for a capability this process would not answer.
     */
    public JsonNode initializeParams() {
        ObjectNode capabilities = JSON.createObjectNode();
        capabilities.set("fs", JSON.createObjectNode().put("readTextFile", false).put("writeTextFile", false));
        capabilities.put("terminal", false);
        return JSON.createObjectNode()
            .put("protocolVersion", PROTOCOL_VERSION)
            .set("clientInfo", JSON.createObjectNode().put("name", CLIENT_NAME).put("version", CLIENT_VERSION))
            .set("clientCapabilities", capabilities);
    }

    /** {@code session/resume} for a resume, {@code session/new} otherwise. Never {@code session/load}. */
    public String sessionMethod(SessionRequest request) {
        if (request == null) throw new IllegalArgumentException("A session request is required");
        return request.resume() ? "session/resume" : "session/new";
    }

    /**
     * Session params: {@code cwd} plus an explicit (possibly empty) {@code mcpServers} list.
     *
     * <p>No model, effort or mode is sent here: the pinned {@code session/new} carries none, and the
     * measured error for a relative cwd is exactly why the absolute project directory is passed as-is.
     */
    public JsonNode sessionParams(SessionRequest request) {
        if (request == null) throw new IllegalArgumentException("A session request is required");
        ObjectNode params = JSON.createObjectNode();
        if (request.resume()) params.put("sessionId", requireText(request.nativeSessionId(), "sessionId"));
        params.put("cwd", requireText(request.cwd(), "cwd"));
        return params.set("mcpServers", JSON.createArrayNode());
    }

    /** {@code session/set_config_option}: the one declared switch point for a live session value. */
    public JsonNode setConfigOptionParams(String sessionId, String configId, String value) {
        return JSON.createObjectNode()
            .put("sessionId", requireText(sessionId, "sessionId"))
            .put("configId", requireControlValue(configId, "configId"))
            // "" is a legal value here (the effort selector's "provider default" token); only framing
            // characters and an unbounded value are refused.
            .put("value", requireTokenValue(value, "value"));
    }

    /** {@code session/close}: the polite native close, after which persisted state stays resumable. */
    public JsonNode closeParams(String sessionId) {
        return JSON.createObjectNode().put("sessionId", requireText(sessionId, "sessionId"));
    }

    /**
     * {@code session/prompt} params carrying the turn's text.
     *
     * <p>An attachment cannot be sent: this profile declares no image capability, so a turn that carries
     * one is refused in the driver before any frame is built.
     */
    public JsonNode promptParams(TurnIntent intent) {
        if (intent == null) throw new IllegalArgumentException("A turn intent is required");
        ArrayNode prompt = JSON.createArrayNode();
        if (!intent.text().isBlank()) prompt.add(JSON.createObjectNode().put("type", "text").put("text", intent.text()));
        return JSON.createObjectNode()
            .put("sessionId", requireText(intent.nativeSessionId(), "sessionId"))
            .set("prompt", prompt);
    }

    /** {@code session/cancel} params: a notification carrying only the session id. */
    public JsonNode cancelParams(String sessionId) {
        return JSON.createObjectNode().put("sessionId", requireText(sessionId, "sessionId"));
    }

    /**
     * The receipt as a session.
     *
     * <p>{@code session/new} answers with its {@code sessionId}; {@code session/resume} answers with the
     * configuration only, so a successful resume binds exactly the id that was requested — the resume itself
     * is the proof for that id, and a fresh session is never substituted for it.
     */
    public DriverSession session(JsonNode result, SessionRequest request) {
        if (result == null || !result.isObject()) throw new IllegalStateException("A session receipt is a JSON object");
        String observed = bounded(text(result.path("sessionId")));
        String nativeSessionId;
        if (request.resume()) {
            if (observed != null && !observed.equals(request.nativeSessionId()))
                throw new IllegalStateException("Native session/resume answered with a different session");
            nativeSessionId = request.nativeSessionId();
        } else {
            if (observed == null) throw new IllegalStateException("Native session binding rejected");
            nativeSessionId = observed;
        }
        return new DriverSession(nativeSessionId, applied(result), catalog(result));
    }

    /**
     * The configuration options of a receipt, in native order.
     *
     * <p>A receipt replaces the whole state: DSH answers {@code set_config_option} with the complete option
     * set, and a model switch changes which effort values exist. Callers therefore pass the options of the
     * <em>last</em> receipt, never a merge of earlier ones.
     */
    static List<JsonNode> configOptions(JsonNode result) {
        List<JsonNode> options = new ArrayList<>();
        for (JsonNode option : result.path("configOptions")) if (option.isObject()) options.add(option);
        return options;
    }

    /**
     * The current value of one config option, or null when the receipt does not carry it.
     *
     * <p>{@code ""} is preserved: it is DSH's own "provider default" token for the effort selector. A
     * missing option and an empty value are different facts.
     */
    static String currentValue(JsonNode result, String configId) {
        for (JsonNode option : result.path("configOptions")) {
            if (!configId.equals(text(option.path("id")))) continue;
            JsonNode current = option.path("currentValue");
            // "" is preserved: it is DSH's own "provider default" token for the effort selector, and a
            // receipt that reports it has reported a real value, not a missing one.
            if (current.isString() && current.asString().length() <= MAX_FIELD_CHARS) return current.asString();
        }
        return null;
    }

    /** What the receipt confirmed; the approval pair stays null because this dialect reports neither. */
    public DriverSession.Applied applied(JsonNode result) {
        return new DriverSession.Applied(
            currentValue(result, MODEL_OPTION), null, null, false,
            currentValue(result, REASONING_OPTION));
    }

    /**
     * Recomputes {@code verified} from the final observed values and the frozen request.
     *
     * <p>Every field the request pinned must match what the receipt reported, and at least one value must
     * have been reported at all: "one of the two matched" is not verification.
     */
    public DriverSession.Applied verified(DriverSession.Applied observed, SessionRequest request) {
        boolean anyObserved = observed.model() != null || observed.thoughtLevel() != null;
        boolean allMatch = (request.model() == null || request.model().equals(observed.model()))
            && (request.thoughtLevel() == null || request.thoughtLevel().equals(observed.thoughtLevel()));
        return new DriverSession.Applied(observed.model(), null, null, anyObserved && allMatch,
            observed.thoughtLevel());
    }

    /**
     * The models and thinking levels one receipt described.
     *
     * <p>The model option is a <b>grouped</b> select: each group is a provider and each leaf is a model
     * whose {@code value} is the complete route token. Leaves are expanded in native order without
     * renaming, and a group with no leaves contributes nothing. A model's own effort list is attached to
     * that model only, because the receipt observed it under that model.
     *
     * <p>Returning null has one cause only: the receipt carries no model option at all, which means nothing
     * was observed. A model option that lists no leaves is still a real observation, so it is published as a
     * catalog body whose model array is empty — the console can then say "this CLI offered nothing" instead of
     * "nobody looked". The thought levels kept beside it are the ones the receipt actually reported.
     */
    public DriverSession.Catalog catalog(JsonNode result) {
        JsonNode modelOption = option(result, MODEL_OPTION);
        if (modelOption == null) return null;
        String currentRoute = bounded(text(modelOption.path("currentValue")));
        ArrayNode levels = levels(result);
        ArrayNode models = JSON.createArrayNode();
        for (JsonNode group : modelOption.path("options")) {
            for (JsonNode leaf : group.path("options")) {
                String value = bounded(text(leaf.path("value")));
                if (value == null || value.isBlank()) continue;
                ObjectNode entry = models.addObject().put("id", value);
                String name = bounded(text(leaf.path("name")));
                entry.put("label", name == null ? value : name);
                String description = bounded(text(leaf.path("description")));
                if (description != null) entry.put("description", description);
                entry.put("default", value.equals(currentRoute));
                // The effort list belongs to the model the receipt was observed under, so only that leaf
                // carries it; another model's list would describe a setting this one may not accept.
                if (value.equals(currentRoute)) entry.set("thoughtLevels", levels.deepCopy());
            }
        }
        ObjectNode body = JSON.createObjectNode();
        body.set("models", models);
        body.set("thoughtLevels", levels);
        return new DriverSession.Catalog(DriverSession.Catalog.SOURCE_SESSION, null, body);
    }

    /** The effort options of one receipt, in native order, including the empty "default" token. */
    private static ArrayNode levels(JsonNode result) {
        ArrayNode levels = JSON.createArrayNode();
        JsonNode effort = option(result, null);
        if (effort == null) return levels;
        String current = text(effort.path("currentValue"));
        for (JsonNode offered : effort.path("options")) {
            JsonNode valueNode = offered.path("value");
            if (!valueNode.isString()) continue;
            // "" is a real token here; only a non-string or an absent value is unusable.
            String value = valueNode.asString();
            if (value.length() > MAX_FIELD_CHARS) continue;
            ObjectNode entry = levels.addObject().put("id", value);
            String name = bounded(text(offered.path("name")));
            entry.put("label", name == null || name.isBlank() ? value : name);
            String description = bounded(text(offered.path("description")));
            if (description != null) entry.put("description", description);
            entry.put("default", value.equals(current));
        }
        return levels;
    }

    /** The first option object with this id, or null. */
    private static JsonNode option(JsonNode result, String configId) {
        for (JsonNode option : result.path("configOptions")) {
            if (configId == null) {
                if (THOUGHT_CATEGORY.equals(text(option.path("category")))) return option;
                continue;
            }
            if (configId.equals(text(option.path("id")))) return option;
        }
        return null;
    }

    /**
     * A permission request as a decision: the raw native id, a question, and every offered option.
     *
     * <p>The pinned bridge sends only {@code sessionId} and {@code toolCall.toolCallId} — no title and no
     * arguments. The question therefore names the tool only when the driver supplies the summary it
     * observed for that call; this method never invents one.
     */
    public Optional<AgentSignal> permission(JsonNode envelope, String toolSummary) {
        if (!"session/request_permission".equals(text(envelope.path("method")))) return Optional.empty();
        JsonNode params = envelope.path("params");
        ObjectNode payload = JSON.createObjectNode();
        payload.set("nativeRef", envelope.get("id").deepCopy());
        payload.put("kind", "permission");
        String callId = bounded(text(params.path("toolCall").path("toolCallId")));
        String question = toolSummary;
        if (question == null || question.isBlank())
            question = callId == null ? "Permission required" : "Permission required for tool call " + callId;
        payload.put("question", question);
        if (callId != null) payload.put("toolCallId", callId);
        ArrayNode options = JSON.createArrayNode();
        for (JsonNode offered : params.path("options")) {
            String id = bounded(text(offered.path("optionId")));
            if (id == null) continue;
            ObjectNode option = options.addObject().put("id", id);
            String name = bounded(text(offered.path("name")));
            option.put("label", name == null || name.isBlank() ? id : name);
            String kind = bounded(text(offered.path("kind")));
            if (kind != null) option.put("kind", kind);
        }
        payload.set("options", options);
        return Optional.of(signal(AgentSignalType.DECISION_REQUEST, payload));
    }

    /**
     * One {@code session/update} as the signals this timeline carries.
     *
     * <p>A single assistant chunk may legitimately be far larger than one signal payload (the bridge
     * commits whole messages, and a 40 000-character message is valid). The signal budget is a persisted
     * JSON size, so text is split on code-point boundaries into pieces that each fit it: the pieces keep
     * the native {@code messageId}, their type and their order, and concatenating them reproduces the
     * native text exactly. A dropped chunk would end the turn "completed" with silent output loss, which is
     * the failure this method exists to prevent.
     */
    public List<AgentSignal> update(JsonNode update) {
        if (!update.isObject()) return List.of();
        return switch (text(update.path("sessionUpdate")) == null ? "" : text(update.path("sessionUpdate"))) {
            case "agent_message_chunk" -> textDelta(update, "stdout");
            case "agent_thought_chunk" -> textDelta(update, "thought");
            case "tool_call", "tool_call_update" -> toolActivity(update, text(update.path("sessionUpdate")))
                .map(List::of).orElse(List.of());
            // config_option_update and usage_update are progress this timeline does not carry yet.
            default -> List.of();
        };
    }

    /**
     * Splits one text chunk into signals that each fit the payload budget.
     *
     * @param stream {@code stdout} for assistant text, {@code thought} for reasoning
     */
    private List<AgentSignal> textDelta(JsonNode update, String stream) {
        JsonNode content = update.path("content").path("text");
        if (!content.isString()) return List.of();
        String messageId = bounded(text(update.path("messageId")));
        // The budget belongs to the whole serialized payload, not to its text field: field names, the
        // stream and a long or escaped messageId all consume it. The overhead is measured on the real
        // skeleton, so a maximal legal messageId cannot push a piece past the persisted limit.
        ObjectNode skeleton = JSON.createObjectNode().put("text", "").put("stream", stream);
        if (messageId != null) skeleton.put("messageId", messageId);
        int overhead = JSON.writeValueAsString(skeleton).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int textBudget = Math.max(1, AgentSignal.MAX_PAYLOAD_BYTES - overhead - 8);
        List<AgentSignal> signals = new ArrayList<>();
        for (String piece : chunks(content.asString(), textBudget)) {
            ObjectNode payload = JSON.createObjectNode().put("text", piece).put("stream", stream);
            if (messageId != null) payload.put("messageId", messageId);
            signals.add(signal(AgentSignalType.TEXT_DELTA, payload));
        }
        return List.copyOf(signals);
    }

    /**
     * Splits text so that every piece's worst-case JSON encoding stays inside {@code textBudget} bytes.
     *
     * <p>The bound assumes the worst case of six bytes per character ({@code \\uXXXX}), which covers ASCII,
     * CJK, emoji and escaped control characters alike, and pieces never split a surrogate pair.
     */
    static List<String> chunks(String text, int textBudget) {
        if (text == null || text.isEmpty()) return List.of("");
        int maxPiece = Math.max(1, textBudget / 6);
        List<String> pieces = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + maxPiece);
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            if (end <= start) end = Math.min(text.length(), start + 1);
            pieces.add(text.substring(start, end));
            start = end;
        }
        return List.copyOf(pieces);
    }

    /**
     * A tool started or finished: the native call id, the tool's name as the title, and the kind.
     *
     * <p>The input is deliberately not published: it is the tool's arguments, and a permission request
     * needs a safe summary rather than the model's raw JSON.
     *
     * <p>The lifecycle comes from the ACP {@code ToolCallStatus} the update carries and from nothing else.
     * {@code pending}/{@code in_progress} is a start, {@code completed}/{@code failed} is an end; an update
     * with no status is a content refresh, <em>not</em> an end, and publishing nothing for it is the whole
     * point — treating "an update arrived" as "the call finished" would invent a state the agent never
     * reported. {@code completed} is ACP's own success statement, but this round's public contract carries
     * no success claim: an ended call without a losing token reads as "finished", and the verbatim
     * {@code nativeStatus} keeps the native fact available. {@code failed} becomes {@code outcome=failed}.
     */
    private Optional<AgentSignal> toolActivity(JsonNode update, String sessionUpdate) {
        String itemId = bounded(text(update.path("toolCallId")));
        if (itemId == null) return Optional.empty();
        String status = text(update.path("status"));
        String lifecycle = toolLifecycle(status);
        // A start may only be announced by the call itself; a later update repeats the same start and
        // would add a second beginning for one activity.
        if (lifecycle == null || ("started".equals(lifecycle) && !"tool_call".equals(sessionUpdate)))
            return Optional.empty();
        String kind = bounded(text(update.path("title")));
        if (kind == null) kind = "tool";
        ObjectNode payload = JSON.createObjectNode().put("itemId", itemId).put("kind", kind)
            .put("text", kind + ": " + ("started".equals(lifecycle) ? "started" : "completed"))
            .put("lifecycle", lifecycle).put("nativeStatus", status);
        String outcome = toolOutcome(status);
        if (outcome != null) payload.put("outcome", outcome);
        return Optional.of(signal(AgentSignalType.TOOL_ACTIVITY, payload));
    }

    /** ACP {@code ToolCallStatus} to the product's two-value lifecycle; null when it said neither. */
    private static String toolLifecycle(String status) {
        if (status == null) return null;
        return switch (status) {
            case "pending", "in_progress" -> "started";
            case "completed", "failed" -> "completed";
            default -> null;
        };
    }

    /**
     * ACP's losing token. {@code completed} is ACP's own statement that the call succeeded, but the public
     * contract carries no success claim this round, so only the losing token becomes an outcome.
     */
    private static String toolOutcome(String status) {
        if (status == null) return null;
        return switch (status) {
            case "failed" -> "failed";
            default -> null;
        };
    }

    /** The turn was admitted at the client; the correlation is this client's own JSON-RPC id. */
    public AgentSignal turnStarted(String correlationId, String nativeSessionId) {
        ObjectNode payload = JSON.createObjectNode();
        putBounded(payload, "correlationId", correlationId);
        putBounded(payload, "nativeThreadId", nativeSessionId);
        return signal(AgentSignalType.TURN_STARTED, payload);
    }

    /**
     * The {@code session/prompt} result as a terminal.
     *
     * <p>{@code end_turn} is the only stop reason this client reads as completion. The pinned bridge also
     * answers {@code end_turn} for several blocked/error endings, which is exactly why the executor keeps
     * the raw reason and the native error beside this signal instead of treating the text stream as proof.
     */
    public AgentSignal turnTerminal(String stopReason, String correlationId) {
        AgentSignalType type = stopReasonToSignal(stopReason);
        ObjectNode payload = JSON.createObjectNode();
        putBounded(payload, "correlationId", correlationId);
        putBounded(payload, "nativeStopReason", stopReason == null ? "missing_stop_reason" : stopReason);
        // The controlled native token travels in `detail` for every terminal, including a clean end: the
        // settlement policy reads the native outcome from that field, so a completed turn stores `end_turn`
        // instead of losing the only native fact it has. It is a token, never the agent's own wording.
        putBounded(payload, "detail", stopReason == null ? "missing_stop_reason" : stopReason);
        return signal(type, payload);
    }

    /** ACP {@code StopReason}: only {@code end_turn} is a completion; everything else fails closed. */
    public static AgentSignalType stopReasonToSignal(String stopReason) {
        if ("end_turn".equals(stopReason)) return AgentSignalType.TURN_COMPLETED;
        if ("cancelled".equals(stopReason)) return AgentSignalType.TURN_INTERRUPTED;
        return AgentSignalType.TURN_FAILED;
    }

    /** A JSON-RPC error response to the prompt: the agent's own refusal, with its bounded message. */
    public AgentSignal turnFailed(String correlationId, String detail) {
        ObjectNode payload = JSON.createObjectNode();
        putBounded(payload, "correlationId", correlationId);
        putBounded(payload, "detail", detail == null || detail.isBlank() ? "native_error" : detail);
        return signal(AgentSignalType.TURN_FAILED, payload);
    }

    /**
     * Encodes a canonical answer as ACP's {@code selected} outcome.
     *
     * <p>The option id is the one the request offered, verbatim. Membership is checked by the driver
     * against the pending request, because only the driver knows what this request actually asked.
     */
    public JsonNode decisionAnswer(JsonNode nativeRef, JsonNode answer) {
        if (nativeRef == null || nativeRef.isNull() || nativeRef.isMissingNode())
            throw new IllegalArgumentException("A decision answer needs the native request reference");
        if (answer == null || !answer.isObject())
            throw new IllegalArgumentException("A decision answer is a JSON object");
        if ("questions".equals(answer.path("kind").asString("")))
            throw new IllegalArgumentException("ACP has no multi-question form");
        JsonNode candidate = answer.has("optionId") ? answer.get("optionId") : answer.get("answer");
        if (candidate == null || !candidate.isString() || candidate.asString().isBlank())
            throw new IllegalArgumentException("A decision answer must name an offered optionId");
        ObjectNode outcome = JSON.createObjectNode().put("outcome", "selected").put("optionId", candidate.asString());
        return JSON.createObjectNode().set("outcome", outcome);
    }

    /** The rejection outcome offered by a request, or {@code cancelled} when it offered none. */
    public JsonNode refusal(JsonNode envelope) {
        for (JsonNode offered : envelope.path("params").path("options")) {
            String kind = text(offered.path("kind"));
            if (!REJECT_ONCE.equals(kind) && !REJECT_ALWAYS.equals(kind)) continue;
            String id = text(offered.path("optionId"));
            if (id == null || id.isBlank()) continue;
            return JSON.createObjectNode().set("outcome",
                JSON.createObjectNode().put("outcome", "selected").put("optionId", id));
        }
        return JSON.createObjectNode().set("outcome", JSON.createObjectNode().put("outcome", "cancelled"));
    }

    private AgentSignal signal(AgentSignalType type, ObjectNode payload) {
        return new AgentSignal(type, SignalOwner.DRIVER, clock.instant(), payload);
    }

    private static void putBounded(ObjectNode payload, String field, String value) {
        String bounded = bounded(value);
        if (bounded != null) payload.put(field, bounded);
    }

    /** A protocol value that may be published: non-blank and within the projection bound. */
    private static String bounded(String value) {
        return value == null || value.isBlank() || value.length() > MAX_FIELD_CHARS ? null : value;
    }

    private static String text(JsonNode node) { return node.isString() ? node.asString() : null; }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    /** A control value that cannot break the NDJSON framing it is written into. */
    private static String requireControlValue(String value, String name) {
        requireText(value, name);
        return requireFramingSafe(value, name);
    }

    /** The same framing rule for a value that may legitimately be empty (DSH's effort default token). */
    private static String requireTokenValue(String value, String name) {
        if (value == null) throw new IllegalArgumentException(name + " must not be null");
        return requireFramingSafe(value, name);
    }

    private static String requireFramingSafe(String value, String name) {
        if (value.length() > MAX_FIELD_CHARS)
            throw new IllegalArgumentException(name + " must not exceed " + MAX_FIELD_CHARS + " characters");
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException(name + " must not contain CR, LF or NUL");
        return value;
    }
}
