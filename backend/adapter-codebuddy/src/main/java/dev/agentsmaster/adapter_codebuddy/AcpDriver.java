package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LinePump;
import dev.agentsmaster.runtime.process.StderrTail;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ACP state machine: what is open, what is in flight, and which signal has already been published.
 *
 * <p>Wire formats live in {@link AcpProfile}; this class only sequences them. Three disciplines shape it:
 *
 * <ul>
 *   <li><b>The turn's terminal is the prompt result.</b> ACP has no native turn id and no admission ack, so
 *       {@link #submit} reports {@link DeliveryEvidence.Kind#WRITTEN}: the bytes were proven written, which
 *       is weaker than the model having received the turn. Nothing here may upgrade that fact.</li>
 *   <li><b>A close is not a terminal.</b> stdout reaching end-of-stream is published once as
 *       {@link DriverSignal.Closed}; a transport that dies mid-turn leaves the turn's outcome unknown, so
 *       no terminal signal is fabricated for it and reconciliation owns the ending.</li>
 *   <li><b>Every server request is answered.</b> An unsupported one is refused with a JSON-RPC error rather
 *       than dropped, because a dropped request keeps the agent waiting forever.</li>
 * </ul>
 */
public final class AcpDriver implements AgentDriver {

    /** Control requests (handshake, session setup, cancel) keep the transport's short response deadline. */
    static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(15);
    /** JSON-RPC "method not found": the honest code for a server request this client cannot serve. */
    static final int METHOD_NOT_SUPPORTED = -32601;
    private static final int MAX_DETAIL_CHARS = 200;
    /** Used only to measure a prompt's encoded size; nothing is sent from here. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AcpProfile profile;
    private final AgentSignalSink sink;
    private final CodeBuddyAcpTransport transport;
    private final LinePump stdout;
    private final StderrTail stderr;
    /** The end of the stream is one fact, however many ways the reader learns it. */
    private final AtomicBoolean closedSignalled = new AtomicBoolean();
    /**
     * The most recent option objects the CLI reported, keyed by config id.
     *
     * <p>A {@code set_config_option} receipt is a fresh snapshot of the whole session configuration: after
     * switching to another model, the thinking levels it lists are the ones that model accepts, and the
     * values the earlier receipt carried may no longer be offered. The last answer per id is kept, because
     * that is what the CLI currently accepts — a catalog built from the initial {@code session/new} receipt
     * would describe the model the session started in, not the one the user selected.
     */
    private final java.util.Map<String, JsonNode> configOptions = new java.util.LinkedHashMap<>();
    private volatile String sessionId;
    /** The frozen adapter-enforcement flag; false means the CLI's own permission behaviour. */
    private volatile boolean readOnly;
    /**
     * Whether the agent declared {@code agentCapabilities.promptCapabilities.image} in {@code initialize}.
     *
     * <p>Null means the agent did not say, which is not the same as "no": an image block may only be sent
     * to an agent that answered {@link Boolean#TRUE}, so an unanswered capability refuses an image turn
     * exactly like {@code false} does.
     */
    private volatile Boolean promptImageCapability;
    private volatile boolean closed;

    public AcpDriver(RuntimeIo io, AgentSignalSink sink) { this(io, sink, new AcpProfile()); }

    /**
     * @param io   the run's pipes, already attached by the supervisor
     * @param sink where understood signals go; it is called from the stdout reader thread and from the
     *             transport's writer thread, so it must be cheap and never block
     */
    public AcpDriver(RuntimeIo io, AgentSignalSink sink, AcpProfile profile) {
        Objects.requireNonNull(io, "io");
        Objects.requireNonNull(sink, "sink");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.sink = sink;
        this.transport = new CodeBuddyAcpTransport(io.stdin(), this::inbound, CONTROL_TIMEOUT);
        this.stdout = new LinePump(io.stdout(), "codebuddy-acp-stdout", new LinePump.Handler() {
            @Override public void line(String line) { transport.receive(line); }
            @Override public void ended(boolean clean) { closedSignal(clean ? EofState.CLEAN : EofState.TRUNCATED); }
            @Override public void failed(RuntimeException failure) { closedSignal(EofState.TRUNCATED); }
        });
        this.stderr = new StderrTail(io.stderr());
        stdout.start();
        stderr.start();
    }

    @Override public CompletionStage<DriverHandshake> initialize() {
        return transport.request("initialize", profile.initializeParams()).thenApply(result -> {
            JsonNode version = result.path("protocolVersion");
            // A version this client was not built against is a broken handshake, not a degraded one: the
            // frames after it are interpreted with rules that may no longer hold.
            if (!version.isIntegralNumber() || version.intValue() != AcpProfile.PROTOCOL_VERSION)
                throw new IllegalStateException("Unsupported ACP protocol version: " + version);
            // The agent's own answer decides whether an image block may ever be sent (acp-initialize.json:
            // agentCapabilities.promptCapabilities.image). A capability it did not mention stays null, so
            // no default is invented on its behalf.
            JsonNode image = result.path("agentCapabilities").path("promptCapabilities").path("image");
            promptImageCapability = image.isBoolean() ? image.asBoolean() : null;
            JsonNode agentInfo = result.path("agentInfo").path("version");
            String cliVersion = agentInfo.isString() && !agentInfo.asString().isBlank() ? agentInfo.asString() : null;
            // The handshake names no model: the catalog is a session receipt fact, so it stays empty here
            // rather than being presented as an enumeration this protocol never made.
            return new DriverHandshake(AcpProfile.PROVIDER_ID, String.valueOf(version.intValue()), cliVersion,
                List.of(), null);
        });
    }

    @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
        if (request == null) throw new IllegalArgumentException("A session request is required");
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("ACP driver is closed"));
        // The frozen flag decides only how this client answers permission requests; the launch separately
        // restricts the tool set. Real anti-write behaviour against the pinned CLI still requires
        // acceptance, so this flag is a request, not a claim that a write was prevented.
        readOnly = AcpProfile.requestedReadOnly(request.extra());
        return transport.request(profile.sessionMethod(request), profile.sessionParams(request))
            .thenCompose(result -> {
                DriverSession session = profile.session(result, request);
                this.sessionId = session.nativeSessionId();
                // Every receipt may update several options together, including a model's default effort.
                remember(result);
                // ACP cannot carry a model or a mode in session/new|load, so an explicit choice is only
                // applied after the session exists — and the receipt of that call is the only evidence it
                // took. Skipping this step would silently run the CLI's own default while the run claims
                // the user's choice (design §8.3).
                return applySelection(session, request);
            });
    }

    /**
     * Applies the explicit choices in order and reports what the receipts confirmed.
     *
     * <p>{@code verified} is recomputed from the final observed values rather than carried along: a fresh
     * session legitimately reports the CLI's default mode, which is not yet a contradiction — only the
     * value after the switch is.
     *
     * <p>The final catalog is rebuilt from the last receipt's options instead of the session receipt's: a
     * model switch changes which thinking levels are offered, and the run's {@code DriverSession.catalog} is
     * what the console caches under that model.
     */
    private CompletionStage<DriverSession> applySelection(DriverSession session, SessionRequest request) {
        String[] observed = {session.applied().model(), session.applied().approvalPolicy(),
            session.applied().thoughtLevel()};
        synchronized (configOptions) {
            updateObserved(configOptions.values(), observed);
        }
        CompletionStage<Void> stage = CompletableFuture.completedFuture(null);
        if (request.model() != null)
            stage = stage.thenCompose(ignored -> setOption(session.nativeSessionId(), AcpProfile.MODEL_OPTION,
                request.model(), observed));
        if (request.approvalPolicy() != null)
            stage = stage.thenCompose(ignored -> setOption(session.nativeSessionId(), "mode",
                request.approvalPolicy(), observed));
        // Deep thinking is a session value of its own: the receipt of this call is the only proof it took,
        // and AppliedSelection turns a receipt that reports another value into CONFIG_MISMATCH instead of
        // letting the run claim an effort the CLI never applied.
        if (request.thoughtLevel() != null)
            stage = stage.thenCompose(ignored -> setOption(session.nativeSessionId(),
                AcpProfile.THOUGHT_LEVEL_OPTION, request.thoughtLevel(), observed));
        return stage.thenApply(ignored -> new DriverSession(session.nativeSessionId(),
            new DriverSession.Applied(observed[0], observed[1], null,
                matches(request, observed[0], observed[1], observed[2]), observed[2]), catalogFromReceipts()));
    }

    private CompletionStage<Void> setOption(String sessionId, String configId, String value, String[] observed) {
        return transport.request("session/set_config_option", profile.setConfigOptionParams(sessionId, configId, value))
            .thenApply(result -> {
                updateObserved(AcpProfile.configOptions(result), observed);
                remember(result);
                return null;
            });
    }

    /**
     * Keeps the option objects one receipt reported, replacing only the ids it actually carries.
     *
     * <p>A per-id replacement rather than a wholesale swap: the pinned CLI answers with the complete set, and
     * a receipt that names fewer ids must not erase the ones it already confirmed. Nothing here copies the
     * request into the map — the options stored are the ones the CLI sent back.
     */
    private void remember(JsonNode receipt) {
        synchronized (configOptions) {
            for (JsonNode option : receipt.path("configOptions")) {
                if (!option.isObject()) continue;
                String id = option.path("id").asString(null);
                if (id == null || id.isBlank()) continue;
                configOptions.put(id, option.deepCopy());
            }
        }
    }

    /** The catalog of the configuration as the last receipt described it; null when nothing was listed. */
    private DriverSession.Catalog catalogFromReceipts() {
        synchronized (configOptions) {
            return profile.catalog(List.copyOf(configOptions.values()));
        }
    }

    private static void updateObserved(java.util.Collection<JsonNode> options, String[] observed) {
        for (JsonNode option : options) {
            int slot = switch (option.path("id").asString("")) {
                case AcpProfile.MODEL_OPTION -> 0;
                case "mode" -> 1;
                case AcpProfile.THOUGHT_LEVEL_OPTION -> 2;
                default -> -1;
            };
            if (slot < 0) continue;
            JsonNode current = option.path("currentValue");
            // Missing options preserve prior observations; a present option with no value clears it.
            observed[slot] = current.isString() && !current.asString().isBlank() ? current.asString() : null;
        }
    }

    private static boolean matches(SessionRequest request, String model, String mode, String thoughtLevel) {
        boolean observed = model != null || mode != null || thoughtLevel != null;
        return observed
            && (request.model() == null || request.model().equals(model))
            && (request.approvalPolicy() == null || request.approvalPolicy().equals(mode))
            && (request.thoughtLevel() == null || request.thoughtLevel().equals(thoughtLevel))
            && request.sandbox() == null;
    }

    /**
     * Writes one {@code session/prompt} and reports the turn as started once the frame is on the wire.
     *
     * <p>{@code TURN_STARTED} is emitted from the write completion, exactly once per submission, so a
     * rejected or expired write never announces a turn that the agent never saw. The prompt's own result
     * becomes the terminal signal later, on the reader thread.
     *
     * <p>Three things are decided <em>before</em> anything is written, because each of them would
     * otherwise produce a frame the agent cannot honour or cannot receive:
     *
     * <ul>
     *   <li>An image turn needs the agent's declared {@code promptCapabilities.image}. Without it the turn
     *       is refused and never downgraded to text: silently dropping the images would send a message the
     *       user did not admit.</li>
     *   <li>The params are built inside a try/catch: an attached image whose controlled file cannot be
     *       read is a refusal, not an unknown delivery.</li>
     *   <li>An oversized frame is refused against the transport's own write budget, so "no prompt was
     *       written" is stated here rather than inferred from the transport's exception.</li>
     * </ul>
     */
    @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
        if (intent == null) throw new IllegalArgumentException("A turn intent is required");
        if (closed) return CompletableFuture.completedFuture(DeliveryEvidence.unknown("ACP driver is closed"));
        if (intent.hasNativeImages() && !Boolean.TRUE.equals(promptImageCapability))
            return CompletableFuture.completedFuture(DeliveryEvidence.refused(
                "The agent did not declare the prompt image capability"
                    + " (agentCapabilities.promptCapabilities.image); no prompt was written"));
        JsonNode params;
        try {
            params = profile.promptParams(intent);
        } catch (IllegalArgumentException unreadable) {
            return CompletableFuture.completedFuture(DeliveryEvidence.refused(
                "ACP prompt was not built: " + detail(unreadable)));
        }
        long frameBytes = JSON.writeValueAsBytes(params).length;
        if (frameBytes > CodeBuddyAcpTransport.BYTE_BUDGET)
            return CompletableFuture.completedFuture(DeliveryEvidence.refused(
                "ACP prompt is " + frameBytes + " bytes, over the " + CodeBuddyAcpTransport.BYTE_BUDGET
                    + "-byte write budget; no prompt was written"));
        CodeBuddyAcpTransport.AcpRequest admitted;
        try {
            admitted = transport.beginRequest("session/prompt", params,
                CodeBuddyAcpTransport.ResponseLifetime.TURN);
        } catch (RuntimeException rejected) {
            // Admission itself was refused, so nothing was written and the outcome is unknown, not failed:
            // a retry is safe only because the pipeline knows no bytes left this process.
            return CompletableFuture.completedFuture(
                DeliveryEvidence.unknown("ACP prompt was not admitted: " + detail(rejected)));
        }
        String correlationId = reference(admitted.rpcId());
        AtomicBoolean started = new AtomicBoolean();
        admitted.result().whenComplete((result, failure) -> terminal(correlationId, result, failure));
        return admitted.written().handle((ignored, failure) -> {
            if (failure != null)
                return DeliveryEvidence.unknown("ACP prompt frame was not written: " + detail(failure));
            if (started.compareAndSet(false, true))
                publish(profile.turnStarted(correlationId, intent.nativeSessionId()));
            return DeliveryEvidence.written(correlationId);
        });
    }

    @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
        JsonNode result;
        try {
            result = profile.decisionAnswer(nativeRef, answer);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(invalid);
        }
        CompletableFuture<Void> admitted;
        try {
            admitted = transport.reply(nativeRef, result);
        } catch (IllegalArgumentException unknownOrConsumed) {
            return CompletableFuture.failedFuture(unknownOrConsumed);
        }
        String reference = reference(nativeRef);
        return admitted.handle((ignored, failure) -> failure == null
            ? DeliveryEvidence.written(reference)
            : DeliveryEvidence.unknown("ACP decision answer was not written: " + detail(failure)));
    }

    @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
        if (nativeRef == null || nativeRef.isNull() || nativeRef.isMissingNode())
            return CompletableFuture.failedFuture(new IllegalArgumentException("A native request reference is required"));
        try {
            return transport.replyError(nativeRef, errorCode(code),
                message == null || message.isBlank() ? "Request is not supported by this client" : message);
        } catch (IllegalArgumentException unknownOrConsumed) {
            return CompletableFuture.failedFuture(unknownOrConsumed);
        }
    }

    /**
     * Asks the agent to cancel the running turn.
     *
     * <p>{@code requested} only records that the cancel notification was written. ACP gives no proof of
     * stopping, so the interrupted terminal arrives — if it arrives at all — on the prompt result, and the
     * process group's own ending remains the only proof that the turn really stopped.
     */
    @Override public CompletionStage<InterruptResult> interrupt() {
        String bound = sessionId;
        if (bound == null) return CompletableFuture.completedFuture(
            InterruptResult.unsupported("no ACP session is open"));
        try {
            return transport.notify("session/cancel", profile.cancelParams(bound))
                .handle((ignored, failure) -> failure == null
                    ? InterruptResult.requested(bound)
                    : InterruptResult.unsupported("ACP cancel was not written: " + detail(failure)));
        } catch (RuntimeException rejected) {
            return CompletableFuture.completedFuture(
                InterruptResult.unsupported("ACP cancel was not written: " + detail(rejected)));
        }
    }

    /** The bounded stderr tail, for a run's diagnostic evidence. */
    public List<String> stderrTail() { return stderr.tail(); }

    /**
     * Feeds one stdout line. The pump calls this in production; a replay calls it directly so a fixture is
     * interpreted by the same code path without a process.
     */
    void receive(String line) {
        if (!closed) transport.receive(line);
    }

    /** Ends the transport and the pumps. The stream's own end is reported by the pump, never here. */
    @Override public void close() {
        closed = true;
        transport.close();
        stdout.close();
        stderr.close();
    }

    /**
     * One inbound frame: a signal if the profile projects it, otherwise an explicit refusal for a server
     * request this client cannot answer. Unknown notifications and responses are diagnostics only.
     */
    private void inbound(JsonNode message) {
        // Under read-only the client itself answers a write permission with the agent's own rejection
        // option; such a request never reaches the user as an answerable decision.
        if (readOnly && profile.isWritePermission(message)) {
            refuseReadOnlyWrite(message);
            return;
        }
        Optional<AgentSignal> normalized;
        try {
            normalized = profile.normalize(message);
        } catch (RuntimeException malformed) {
            return;
        }
        if (normalized.isPresent()) {
            publish(normalized.get());
            return;
        }
        if (message.has("id") && message.path("method").isString())
            refuseUnsupported(message.get("id"), message.path("method").asString());
    }

    /**
     * Publishes the prompt result as a terminal.
     *
     * <p>A JSON-RPC error response is the agent's own refusal and becomes {@code TURN_FAILED}. A transport
     * failure (close, expired write) is not: the turn's outcome is unknown, and only the executor's
     * reconciliation may name it.
     */
    private void terminal(String correlationId, JsonNode result, Throwable failure) {
        if (failure != null) {
            if (failure instanceof CodeBuddyProtocolException protocol)
                publish(profile.turnFailed(correlationId, protocol.rpcMessage()));
            return;
        }
        JsonNode stopReason = result == null ? null : result.path("stopReason");
        publish(profile.turnTerminal(stopReason != null && stopReason.isString() ? stopReason.asString() : null,
            correlationId));
    }

    private void refuseUnsupported(JsonNode nativeRef, String method) {
        try {
            transport.replyError(nativeRef, METHOD_NOT_SUPPORTED,
                "Method is not supported by this client: " + boundedMethod(method));
        } catch (RuntimeException alreadyAnswered) {
            // A duplicate or consumed id is not ours to answer twice.
        }
    }

    private void publish(AgentSignal signal) { sink.accept(DriverSignal.of(signal)); }

    /**
     * Answers a write permission with the agent's own rejection, and treats any failed delivery as an
     * unknown fact rather than a refusal that happened.
     *
     * <p>A synchronously refused admission (closed transport, full queue, exceeded write budget) and an
     * asynchronously failed or expired write both leave the delivery unknown: the agent may or may not
     * have seen the request, and this client must not claim either a refusal or a native failure. The
     * driver publishes the existing truncated-close fact itself — the executor must not have to wait for
     * the child to exit or for a blocked stdout read — and then ends the transport. No terminal signal is
     * fabricated, and the frame is never retried.
     */
    private void refuseReadOnlyWrite(JsonNode message) {
        CompletionStage<Void> admitted;
        try {
            admitted = transport.reply(message.get("id"), profile.readOnlyRefusal(message));
        } catch (RuntimeException notAdmitted) {
            closeAfterUndeliveredRefusal(notAdmitted);
            return;
        }
        admitted.whenComplete((ignored, failure) -> {
            if (failure != null) closeAfterUndeliveredRefusal(failure);
        });
    }

    private void closeAfterUndeliveredRefusal(Throwable failure) {
        System.getLogger(AcpDriver.class.getName()).log(System.Logger.Level.WARNING,
            "read-only refusal delivery is unknown; closing the transport so the ending is reconciled", failure);
        // Publish the existing end fact before closing the pump: the executor must see it even when the
        // child keeps waiting for a permission answer or a blocked read never returns.
        closedSignal(EofState.TRUNCATED);
        close();
    }

    private void closedSignal(EofState eof) {
        if (closedSignalled.compareAndSet(false, true)) sink.accept(DriverSignal.closed(eof));
    }

    /** The client's own correlation as text; the wire id may legitimately be a number. */
    private static String reference(JsonNode rpcId) {
        return rpcId == null || rpcId.isNull() ? null : rpcId.asString();
    }

    private static String boundedDetail(String value) {
        return value.length() > MAX_DETAIL_CHARS ? value.substring(0, MAX_DETAIL_CHARS) : value;
    }

    private static String boundedMethod(String method) {
        return method == null ? "unknown" : boundedDetail(method);
    }

    private static String detail(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : boundedDetail(message);
    }

    /** The JSON-RPC error code to answer with: an explicit numeric code, else "method not found". */
    static int errorCode(String code) {
        if (code == null || code.isBlank()) return METHOD_NOT_SUPPORTED;
        try {
            return Integer.parseInt(code.trim());
        } catch (NumberFormatException notANumber) {
            return METHOD_NOT_SUPPORTED;
        }
    }
}
