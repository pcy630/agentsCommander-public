package dev.agentsmaster.adapter_dsh;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The DSH ACP state machine: what is open, what is in flight, and which signal has already been published.
 *
 * <p>Wire formats live in {@link DshProfile}; this class only sequences them. The rules it enforces come
 * from the measured rc.5 behaviour:
 *
 * <ul>
 *   <li><b>A turn's terminal is the prompt's own result.</b> ACP has no admission acknowledgement and no
 *       native turn id, so {@link #submit} reports {@link DeliveryEvidence.Kind#WRITTEN} — bytes proven
 *       written, which is weaker than "the model received it" — and never upgrades that fact.</li>
 *   <li><b>A native close is a request, not a proof of stopping.</b> {@link #prepareClose} asks the agent to
 *       close its session and is bounded by the caller; the process group's ending is still the only proof,
 *       and the transport's own end publishes {@link DriverSignal.Closed} without fabricating a terminal.</li>
 *   <li><b>A permission answer is bound to the request that asked.</b> The typed JSON-RPC id, the session and
 *       the pending entry are checked together, the option id must be one this request offered, and the
 *       entry is consumed on the first answer, so a duplicate click or a late answer from a previous process
 *       cannot authorize anything.</li>
 * </ul>
 */
public final class DshDriver implements AgentDriver {

    /** Control requests keep the transport's short response deadline at the call sites that bound them. */
    static final int METHOD_NOT_SUPPORTED = -32601;
    private static final int MAX_DETAIL_CHARS = 200;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DshProfile profile;
    private final AgentSignalSink sink;
    private final DshTransport transport;
    private final LinePump stdout;
    private final StderrTail stderr;
    private final AtomicBoolean closedSignalled = new AtomicBoolean();

    private volatile String sessionId;
    private volatile boolean closed;
    /** The option objects of the most recent receipt, in native order: DSH replaces this state whole. */
    private volatile List<JsonNode> options = List.of();
    /** Permission requests this connection may still answer, keyed by their typed native reference. */
    private final Map<JsonNode, PendingPermission> pendingPermissions = new LinkedHashMap<>();
    /** In-flight handoffs only; guarded by pendingPermissions, completed outside that monitor. */
    private final java.util.Set<CompletableFuture<Void>> permissionPublications = new java.util.HashSet<>();
    /** Lets EOF follow a native terminal already admitted, even if its sink has not returned yet. */
    private CompletableFuture<Void> terminalPublication;
    /**
     * True from the moment this connection asked to cancel until the next terminal or session.
     *
     * <p>A permission request that arrives while it is set is not an answerable decision: the turn it
     * belongs to is being stopped, and a card the user can still click would authorize work this run
     * already abandoned.
     */
    private volatile boolean cancelRequested;
    /** Safe summaries of tool calls this session has already announced, by native call id. */
    private final Map<String, ToolSummary> toolSummaries = new LinkedHashMap<>();

    /**
     * Bounded observed title/path/workdir and a fixed derived command category, never the raw input tree.
     *
     * <p>The category can arrive before its tool title; permission checks the observed title before showing
     * it. Session and turn ownership prevent a later turn from inheriting a summary it never saw.
     */
    private record ToolSummary(String sessionId, long turn, String title, String path, String command,
                               String workdir) {}

    /** One answerable permission request, bound to the connection, session and the request instance. */
    private record PendingPermission(String sessionId, List<String> optionIds, JsonNode wireId, long instance, long turn) {}

    /** Distinguishes this connection's references from any previous one's, across reconnects. */
    private final String connectionId = java.util.UUID.randomUUID().toString();
    private final java.util.concurrent.atomic.AtomicLong requestInstances = new java.util.concurrent.atomic.AtomicLong();
    /**
     * Whether the current turn may still produce answerable permission requests.
     *
     * <p>It is a property of the connection's current turn, not a second life cycle: a new prompt opens it,
     * and a cancel, terminal or stream end closes it. A late request after any of those is refused instead of
     * becoming a new decision card.</p>
     */
    private volatile boolean acceptingPermissions;

    /**
     * Whether the connection's single prompt has settled.
     *
     * <p>DSH runs one prompt per session: a second {@code submit} while the first is still unanswered would
     * start a turn whose terminal can never be told apart from the first one's. A cancel only asks the agent
     * to stop, and an unknown delivery cannot prove the agent never started, so neither settles this fact.
     */
    /**
     * Whether the connection's single prompt has settled. It is guarded by the same monitor that decides which
     * submit owns the session; a volatile read alone would let two callers both observe "settled".
     */
    private boolean promptSettled = true;

    /**
     * The turn that owns the in-flight prompt RPC, or {@code -1} when none does. Guarded by the pending monitor.
     *
     * <p>It is deliberately separate from {@link #turnGeneration}: a cancel withdraws permission to answer new
     * requests but does not settle the prompt RPC, so the agent's own {@code cancelled} result must still be
     * able to end its own turn.
     */
    private long activePromptOwner = -1;
    /** Guarded by pendingPermissions; EOF cannot reopen a prompt slot. */
    private boolean promptTransportEnded;

    /**
     * The turn a card or answer belongs to. It is bumped when a turn opens and whenever one ends, so an
     * answer claimed under one generation cannot be written after a cancel/terminal of that generation, and
     * a card admitted under one generation cannot be registered once another one has begun.
     */
    private final java.util.concurrent.atomic.AtomicLong turnGeneration = new java.util.concurrent.atomic.AtomicLong();

    public DshDriver(RuntimeIo io, AgentSignalSink sink) { this(io, sink, new DshProfile()); }

    public DshDriver(RuntimeIo io, AgentSignalSink sink, DshProfile profile) {
        Objects.requireNonNull(io, "io");
        Objects.requireNonNull(sink, "sink");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.sink = sink;
        this.transport = new DshTransport(io.stdin(), this::inbound);
        this.stdout = new LinePump(io.stdout(), "dsh-acp-stdout", new LinePump.Handler() {
            @Override public void line(String line) { transport.receive(line); }
            @Override public void ended(boolean clean) { streamEnded(clean ? EofState.CLEAN : EofState.TRUNCATED); }
            @Override public void failed(RuntimeException failure) { streamEnded(EofState.TRUNCATED); }
        });
        this.stderr = new StderrTail(io.stderr());
        stdout.start();
        stderr.start();
    }

    /**
     * {@code initialize}: the protocol version is the only promise this handshake makes.
     *
     * <p>{@code cliVersion} stays null on purpose. The agent answers {@code agentInfo.version=0.0.1}, which
     * is the bridge's own version and not the installed CLI's; presenting it as the CLI version would be a
     * fabricated diagnostic. The real version comes from a controlled {@code dsh --version} probe.
     */
    @Override public CompletionStage<DriverHandshake> initialize() {
        return transport.request("initialize", profile.initializeParams()).thenApply(result -> {
            JsonNode version = result.path("protocolVersion");
            if (!version.isIntegralNumber() || version.intValue() != DshProfile.PROTOCOL_VERSION)
                throw new IllegalStateException("protocol_validation_failed: the agent did not answer"
                    + " protocolVersion " + DshProfile.PROTOCOL_VERSION + " as an integer");
            return new DriverHandshake(DshProfile.PROVIDER_ID, String.valueOf(version.intValue()), null,
                List.of(), null);
        });
    }

    /**
     * Starts or resumes exactly the session the request names, then applies the frozen selection.
     *
     * <p>A resume the agent cannot satisfy fails here. It is never retried as {@code session/new}: a fresh
     * session presented as the continuation of the old one is the one fact the user would never discover.
     * Because the resume receipt carries no session id, the requested id is bound on success — the resume
     * itself is the proof for exactly that id.
     */
    @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
        if (request == null) throw new IllegalArgumentException("A session request is required");
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("ACP driver is closed"));
        return transport.request(profile.sessionMethod(request), profile.sessionParams(request))
            .thenCompose(result -> {
                DriverSession session = profile.session(result, request);
                this.sessionId = session.nativeSessionId();
                this.options = DshProfile.configOptions(result);
                this.acceptingPermissions = false;
                return applySelection(session, request);
            });
    }

    /**
     * Applies the frozen model and thinking effort, one receipt at a time.
     *
     * <p>DSH cannot carry either in {@code session/new|resume}, so an explicit choice is a
     * {@code session/set_config_option} after the session exists, and the receipt of that call is the only
     * evidence it took. Each receipt replaces the whole option state, so the last one is what this driver
     * remembers.
     */
    private CompletionStage<DriverSession> applySelection(DriverSession session, SessionRequest request) {
        CompletionStage<Void> stage = CompletableFuture.completedFuture(null);
        if (request.model() != null)
            stage = stage.thenCompose(ignored ->
                setOption(session.nativeSessionId(), DshProfile.MODEL_OPTION, request.model()));
        if (request.thoughtLevel() != null)
            stage = stage.thenCompose(ignored ->
                setOption(session.nativeSessionId(), DshProfile.REASONING_OPTION, request.thoughtLevel()));
        return stage.thenApply(ignored -> {
            DriverSession.Applied observed = profile.applied(lastReceipt());
            return new DriverSession(session.nativeSessionId(), profile.verified(observed, request),
                profile.catalog(lastReceipt()));
        });
    }

    private CompletionStage<Void> setOption(String sessionId, String configId, String value) {
        return transport.request("session/set_config_option",
                profile.setConfigOptionParams(sessionId, configId, value))
            .thenApply(result -> {
                options = DshProfile.configOptions(result);
                return null;
            });
    }

    /** The last receipt observed; the initial one when no switch happened. */
    private JsonNode lastReceipt() {
        return JSON.createObjectNode().set("configOptions", JSON.valueToTree(options));
    }

    /** DSH enumerates models only in a session receipt, so there is nothing to ask here. */
    @Override public CompletionStage<DriverSession.Catalog> catalog() {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Writes one {@code session/prompt} and reports the turn as started once the frame is on the wire.
     *
     * <p>An attachment is refused before anything is written: this profile declares no image capability and
     * carries no attachment blocks, so downgrading the turn to text would send a message the user did not
     * admit. The prompt's result becomes the terminal later, on the reader thread.
     */
    @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
        if (intent == null) throw new IllegalArgumentException("A turn intent is required");
        if (closed) return CompletableFuture.completedFuture(DeliveryEvidence.unknown("ACP driver is closed"));
        if (intent.hasAttachments())
            return CompletableFuture.completedFuture(DeliveryEvidence.refused(
                "This provider does not declare the prompt image capability; no prompt was written"));
        JsonNode params;
        try {
            params = profile.promptParams(intent);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(
                DeliveryEvidence.refused("ACP prompt was not built: " + detail(invalid)));
        }
        // The turn context is established before the frame can exist: a peer that answers inside the write may
        // already send a permission request, and it belongs to this turn.
        // One prompt at a time, decided in one step: the check, the claim, the new generation and the retirement
        // of the previous turn's cards all happen under the same monitor, so exactly one submit can win and a
        // refused one leaves no trace. No OS write happens inside this block.
        long claimedTurn;
        synchronized (pendingPermissions) {
            if (closed || promptTransportEnded)
                return CompletableFuture.completedFuture(DeliveryEvidence.unknown("ACP driver is closed"));
            if (!promptSettled)
                return CompletableFuture.completedFuture(DeliveryEvidence.refused(
                    "This ACP session already has a prompt that has not settled; no prompt was written"));
            promptSettled = false;
            claimedTurn = turnGeneration.incrementAndGet();
            activePromptOwner = claimedTurn;
            acceptingPermissions = true;
            pendingPermissions.clear();
        }
        DshTransport.Pending admitted = transport.beginRequest("session/prompt", params);
        CompletableFuture<Void> written = admitted.written();
        CompletableFuture<JsonNode> answered = admitted.response();
        String correlationId = Long.toString(nextCorrelation());
        // Publishing is part of the delivery stage: the caller only learns WRITTEN after the start signal
        // exists. The response is subscribed only once that start is published, so a response that arrives
        // inside the write/flush cannot be turned into a terminal ahead of TURN_STARTED.
        CompletableFuture<Void> started = written.thenRun(
            () -> publishedTurnStarted(intent.nativeSessionId(), correlationId));
        written.whenComplete((ignored, writeFailure) -> {
            if (writeFailure != null) promptWriteFailed(claimedTurn);
        });
        started.whenComplete((ignored, startFailure) -> {
            if (startFailure == null) answered.whenComplete((result, failure) -> terminal(claimedTurn, correlationId, result, failure));
        });
        return started.handle((ignored, failure) -> failure == null
            ? DeliveryEvidence.written(correlationId)
            : DeliveryEvidence.unknown("ACP prompt frame was not written: " + ioFailure(causeOf(failure))));
    }

    private static Throwable causeOf(Throwable failure) {
        if (failure == null) return new IllegalStateException("unknown write failure");
        return failure.getCause() == null ? failure : failure.getCause();
    }

    private long correlationSequence;

    private synchronized long nextCorrelation() { return ++correlationSequence; }

    private void publishedTurnStarted(String nativeSessionId, String correlationId) {
        publish(profile.turnStarted(correlationId, nativeSessionId));
    }

    /**
     * Answers one permission request this connection is still waiting for.
     *
     * <p>Every check runs before the entry is consumed: a wrong option, a foreign session or a stale
     * reference must leave a still-legitimate request answerable, so the user can choose again instead of
     * losing the question to a mistyped click.
     */
    @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
        JsonNode result;
        try {
            result = profile.decisionAnswer(nativeRef, answer);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(invalid);
        }
        JsonNode ref = permissionKey(nativeRef);
        PendingPermission pending;
        long claimedTurn;
        String optionId = result.path("outcome").path("optionId").asString(null);
        // One critical section decides and consumes: two concurrent answers, or an answer racing a cancel,
        // cannot both pass, and a refused answer never removes a still-legitimate request. A card from a
        // turn that already ended is not answerable, even though it was registered before that end.
        synchronized (pendingPermissions) {
            // An unknown reference is unknown whatever the turn state says; a registered card from a turn that
            // already ended is reported as inactive instead.
            pending = pendingPermissions.get(ref);
            if (pending == null)
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "No pending permission request matches this reference"));
            if (!acceptingPermissions || pending.turn() != turnGeneration.get()
                    || pending.turn() != activePromptOwner)
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "The turn that asked is no longer active; this decision cannot be delivered"));
            if (pending.sessionId() != null && !pending.sessionId().equals(sessionId))
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "The permission request belongs to another session"));
            if (optionId == null || !pending.optionIds().contains(optionId))
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "The answer names an option this request did not offer"));
            pendingPermissions.remove(ref);
            claimedTurn = pending.turn();
        }
        long claimed = claimedTurn;
        return transport.reply(pending.wireId(), result, () -> turnGeneration.get() == claimed)
            .handle((ignored, failure) -> failure == null
                ? DeliveryEvidence.written(reference(pending.wireId()))
                : failure instanceof DshTransport.StaleFrameException
                    ? DeliveryEvidence.unknown("the turn ended before this answer was written")
                    : DeliveryEvidence.unknown("ACP decision answer was not written: " + ioFailure(causeOf(failure))));
    }

    /** Refuses one server request this client cannot answer, so the agent stops waiting. */
    @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
        if (nativeRef == null || nativeRef.isNull() || nativeRef.isMissingNode())
            return CompletableFuture.failedFuture(new IllegalArgumentException("A native request reference is required"));
        JsonNode ref = permissionKey(nativeRef);
        PendingPermission pending;
        synchronized (pendingPermissions) {
            pending = pendingPermissions.get(ref);
            if (pending == null)
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "No pending permission request matches this reference"));
            if (!acceptingPermissions || pending.turn() != turnGeneration.get()
                    || pending.turn() != activePromptOwner)
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "The turn that asked is no longer active; this decision cannot be delivered"));
            if (pending.sessionId() != null && !pending.sessionId().equals(sessionId))
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "The permission request belongs to another session"));
            pendingPermissions.remove(ref);
        }
        // The wire answer carries the agent's own typed id and keeps its original turn until writer claim.
        return transport.replyError(pending.wireId(), errorCode(code),
            message == null || message.isBlank() ? "Request is not supported by this client" : message,
            () -> turnGeneration.get() == pending.turn());
    }

    /**
     * Asks the agent to cancel the running turn.
     *
     * <p>{@code requested} only records that the notification was written. The pinned profile cancels
     * autonomous work when no ACP prompt is in flight, and a running turn reports {@code cancelled} on its
     * own result — so stopping is still proven by the process group, never by this call.
     */
    @Override public CompletionStage<InterruptResult> interrupt() {
        String bound = sessionId;
        if (bound == null)
            return CompletableFuture.completedFuture(InterruptResult.unsupported("no ACP session is open"));
        // Cancellation starts here: a request that arrives later, or an answer the user clicked after
        // asking to stop, must not be delivered to an agent that is being interrupted. The pending entry is
        // dropped before the notification is written so no window exists in which a stale answer wins.
        CompletableFuture<Void> handedOff;
        synchronized (pendingPermissions) {
            withdrawPermissions();
            handedOff = permissionHandoffs();
        }
        // The notification is sent immediately. Its returned fact also orders previously admitted
        // decision handoffs before cancellation completion; no caller or pending monitor waits here.
        return transport.notify("session/cancel", profile.cancelParams(bound)).handle((ignored, failure) ->
            failure == null ? InterruptResult.requested(bound)
                : InterruptResult.unsupported("ACP cancel was not written: " + ioFailure(causeOf(failure))))
            .thenCombine(handedOff, (result, ignored) -> result);
    }

    /**
     * Asks the agent to close its session before the supervisor stops the process group.
     *
     * <p>The caller bounds the wait. A close the agent refuses is reported as a failed stage, not as a
     * stopped process, and the persisted session stays resumable either way.
     */
    /**
     * The one native session close for this connection, cached as a stage.
     *
     * <p>A second caller must observe the <em>same</em> fact, not a fresh "already done": with three
     * independent flags a later dispatcher or cleanup pass could treat a close that is still in flight (or
     * one that failed) as settled and stop the process underneath it. Everyone awaits this stage; each
     * caller still applies its own budget to that wait.
     */
    private final java.util.concurrent.atomic.AtomicReference<CompletionStage<Void>> sessionClose =
        new java.util.concurrent.atomic.AtomicReference<>();

    @Override public CompletionStage<Void> prepareClose() {
        String bound = sessionId;
        if (closed || bound == null) return CompletableFuture.completedFuture(null);
        CompletionStage<Void> existing = sessionClose.get();
        if (existing != null) return existing;
        // The placeholder is installed atomically *before* anything is written: two concurrent callers can
        // therefore never each send a close, and the loser shares the winner's real outcome instead of
        // being told the close already happened.
        CompletableFuture<Void> placeholder = new CompletableFuture<>();
        if (!sessionClose.compareAndSet(null, placeholder)) return sessionClose.get();
        CompletableFuture<Void> real = transport.request("session/close", profile.closeParams(bound))
            .thenApply(ignored -> null);
        real.whenComplete((ignored, failure) -> {
            if (failure == null) placeholder.complete(null);
            else placeholder.completeExceptionally(failure);
        });
        return placeholder;
    }

    /** The bounded stderr tail, for a run's diagnostic evidence. */
    public List<String> stderrTail() { return stderr.tail(); }

    /** Feeds one stdout line; the pump calls this in production and a replay calls it directly. */
    void receive(String line) { if (!closed) transport.receive(line); }

    /** Ends the transport and the pumps. The stream's own end is reported by the pump, never here. */
    @Override public void close() {
        synchronized (pendingPermissions) {
            closed = true;
            promptTransportEnded = true;
            promptSettled = false;
            activePromptOwner = -1;
            sessionId = null;
            withdrawPermissions();
        }
        synchronized (toolSummaries) { toolSummaries.clear(); }
        transport.close();
        stdout.close();
        stderr.close();
    }

    /**
     * One inbound frame: a projected signal, or an explicit refusal for a server request this client cannot
     * answer.
     */
    private void inbound(JsonNode message) {
        String method = message.path("method").asString(null);
        // Every inbound fact belongs to one session on this connection. A frame without a session id, or one
        // naming another session, is not this connection's: it must not be published, and a permission
        // request for it must not become answerable.
        String frameSession = message.path("params").path("sessionId").asString(null);
        String bound = sessionId;
        boolean owned = frameSession != null && bound != null && frameSession.equals(bound);
        if (!owned) {
            if ("session/request_permission".equals(method) && message.has("id"))
                refuseUnsupported(message.get("id"), "session/request_permission");
            return;
        }
        if ("session/request_permission".equals(method)) {
            permission(message);
            return;
        }
        List<AgentSignal> normalized;
        // Routing boundary: only the announced update method may reach the projection. An unknown request is
        // answered with the existing unsupported refusal, and an unknown notification is dropped silently.
        if (!"session/update".equals(method)) {
            if (message.has("id") && method != null) refuseUnsupported(message.get("id"), method);
            return;
        }
        // The turn this update belongs to is fixed before anything is projected: a remembered summary can never
        // be re-identified by a generation read after the fact.
        long observedTurn = turnGeneration.get();
        try {
            rememberTool(message.path("params").path("update"), bound, observedTurn);
            normalized = profile.update(message.path("params").path("update"));
        } catch (RuntimeException malformed) {
            return;
        }
        if (!normalized.isEmpty()) {
            for (AgentSignal signal : normalized) publish(signal);
            return;
        }
        if (message.has("id") && method != null)
            refuseUnsupported(message.get("id"), method);
    }

    /** Remembers a tool's safe summary so a later permission request can name what is being approved. */
    private void rememberTool(JsonNode update, String bound, long observedTurn) {
        String kind = update.path("sessionUpdate").asString(null);
        if (!"tool_call".equals(kind) && !"tool_call_update".equals(kind)) return;
        String callId = update.path("toolCallId").asString(null);
        if (callId == null || callId.isBlank()) return;
        JsonNode titleNode = update.path("title");
        JsonNode pathNode = update.path("rawInput").path("path");
        JsonNode rawInput = update.path("rawInput");
        boolean commandPresent = rawInput.has("command");
        JsonNode commandNode = rawInput.path("command");
        JsonNode workdirNode = update.path("rawInput").path("workdir");
        String title = titleNode.isString() ? display(titleNode.asString(), 200) : null;
        String path = pathNode.isString() ? display(pathNode.asString(), 512) : null;
        // The workdir is shown as observed; the command becomes a derived category, never its own text.
        String workdir = workdirNode.isString() ? display(workdirNode.asString(), 512) : null;
        String command = commandPresent
            ? commandNode.isString() ? commandCategory(commandNode.asString()) : COMPLEX_COMMAND
            : null;
        if (title == null && path == null && !commandPresent && workdir == null) return;
        synchronized (toolSummaries) {
            // A record from an ended turn is not evidence for the current one: late updates may not revive it.
            if (!acceptingPermissions || bound == null || turnGeneration.get() != observedTurn) return;
            ToolSummary known = toolSummaries.get(callId);
            boolean same = known != null && known.turn() == observedTurn && bound.equals(known.sessionId());
            String mergedTitle = title != null ? title : same ? known.title() : null;
            String mergedPath = path != null ? path : same ? known.path() : null;
            // Present invalid input retires an earlier category; only an absent field can inherit it.
            String mergedCommand = commandPresent ? command : same ? known.command() : null;
            String mergedWorkdir = workdir != null ? workdir : same ? known.workdir() : null;
            if (mergedTitle == null && mergedPath == null && mergedCommand == null && mergedWorkdir == null) return;
            toolSummaries.put(callId, new ToolSummary(bound, observedTurn, mergedTitle, mergedPath,
                mergedCommand, mergedWorkdir));
        }
    }

    /** The fixed label stored for a command whose shape is not one of the reviewed simple ones. */
    private static final String COMPLEX_COMMAND = "\u0000complex";

    /**
     * A reviewed, derived category for an observed command: a fixed constant, never the command's own text.
     *
     * <p>Only a whole-string shape of plain tokens over a small character set reaches the table, so a compound
     * shell expression can never be shown as its harmless-looking first word. This is a display category, not a
     * safety verdict and not a permission to execute.</p>
     */
    private static String commandCategory(String command) {
        if (command == null || command.isBlank() || command.length() > 4096) return COMPLEX_COMMAND;
        for (int index = 0; index < command.length(); index++) {
            char character = command.charAt(index);
            boolean plain = character >= 'a' && character <= 'z' || character >= 'A' && character <= 'Z'
                || character >= '0' && character <= '9' || character == ' '
                || "_.:/=,@%+-".indexOf(character) >= 0;
            if (!plain) return COMPLEX_COMMAND;
        }
        String[] tokens = command.trim().split(" +");
        if (tokens.length >= 2 && "git".equals(tokens[0])
            && List.of("status", "diff", "log", "show").contains(tokens[1]))
            return "git " + tokens[1];
        if ("pwd".equals(tokens[0]) || "ls".equals(tokens[0])) return tokens[0];
        for (String known : List.of("Get-ChildItem", "Get-Content", "Get-Location", "Test-Path"))
            if (known.equalsIgnoreCase(tokens[0])) return known;
        return COMPLEX_COMMAND;
    }

    /** A derived candidate is shown only under its currently observed tool title. */
    private static String commandForTitle(String title, String category) {
        if (category == null) return null;
        if ("bash".equals(title)
            && List.of("git status", "git diff", "git log", "git show", "pwd", "ls").contains(category))
            return category;
        if ("pwsh".equals(title)
            && List.of("Get-ChildItem", "Get-Content", "Get-Location", "Test-Path").contains(category))
            return category;
        return COMPLEX_COMMAND;
    }

    /**
     * A bounded, single-line display value for a field the agent published.
     *
     * <p>Control and format characters are dropped so a summary cannot rewrite a console line; a value that is
     * cut is marked as cut. Nothing here resolves, normalises or rewrites the agent's path.</p>
     */
    private static String display(String value, int limit) {
        if (value == null) return null;
        StringBuilder shown = new StringBuilder(Math.min(value.length(), limit));
        int codePoints = 0;
        for (int index = 0; index < value.length(); ) {
            int codePoint = value.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.FORMAT) continue;
            if (codePoints == limit) { shown.append("…（已截断）"); break; }
            shown.appendCodePoint(codePoint);
            codePoints++;
        }
        String shownText = shown.toString();
        return shownText.isBlank() ? null : shownText;
    }

    /**
     * Publishes a permission request as a decision, remembering what may be answered.
     *
     * <p>The request carries only a tool call id; the summary comes from the tool update this connection
     * already saw, so the console explains what is being approved without guessing from the arguments.
     */
    private void permission(JsonNode message) {
        String bound = sessionId;
        // The generation this request belongs to is fixed on entry: a card admitted under one turn can never be
        // registered, published or answered under another one.
        long turn = turnGeneration.get();
        // A request is answerable only while the current turn may still accept one: after a cancel, a
        // terminal, an EOF or a close it is refused rather than turned into a new card.
        if (!acceptingPermissions || bound == null) {
            refuseUnsupported(message.get("id"), "session/request_permission");
            return;
        }
        String callId = message.path("params").path("toolCall").path("toolCallId").asString(null);
        String summary;
        synchronized (toolSummaries) {
            ToolSummary known = callId == null ? null : toolSummaries.get(callId);
            // Only what this session observed in this very turn may describe the request being asked about.
            boolean usable = known != null && bound.equals(known.sessionId()) && known.turn() == turn;
            String title = usable && known.title() != null ? known.title() : "工具";
            String target = usable && known.path() != null ? known.path() : "目标未观察";
            String category = usable ? commandForTitle(known.title(), known.command()) : null;
            String commandText = category == null ? "命令未观察"
                : COMPLEX_COMMAND.equals(category) ? "复杂或未识别命令（内容已隐藏）"
                : "命令：" + category + "（参数已隐藏）";
            String workdir = usable && known.workdir() != null ? known.workdir() : "工作目录未观察";
            summary = title + " · 目标：" + target + " · " + commandText + " · 工作目录：" + workdir;
        }
        Optional<AgentSignal> projected;
        try {
            projected = profile.permission(message, summary);
        } catch (RuntimeException malformed) {
            return;
        }
        if (projected.isEmpty()) {
            refuseUnsupported(message.get("id"), "session/request_permission");
            return;
        }
        var ids = new java.util.ArrayList<String>();
        for (JsonNode offered : message.path("params").path("options")) {
            String id = offered.path("optionId").asString(null);
            if (id != null) ids.add(id);
        }
        JsonNode wireId = message.get("id").deepCopy();
        long instance = requestInstances.incrementAndGet();
        // The public reference binds the connection, the session and this request instance; the wire frame
        // still answers with the agent's own typed id (numeric 0 is not the string "0"). An old reference can
        // therefore never answer a later request that happens to reuse the same wire id, and a reference from
        // a previous connection can never be consumed by this one.
        ObjectNode reference = JSON.createObjectNode()
            .put("connection", connectionId)
            .put("session", bound)
            .put("instance", instance);
        reference.set("rpcId", wireId);
        JsonNode key = permissionKey(reference);
        // Finish projection before admission. A paused projection cannot register after withdrawal.
        AgentSignal signal = withReference(projected.get(), reference);
        CompletableFuture<Void> handedOff = new CompletableFuture<>();
        synchronized (pendingPermissions) {
            // The same short critical section revalidates the turn the request entered under: a cancel or a
            // terminal that landed while this frame was being projected must not produce a fresh card.
            if (!acceptingPermissions || turnGeneration.get() != turn) {
                refuseUnsupported(wireId, "session/request_permission (turn ended)");
                return;
            }
            // A repeated unfinished wire id is a protocol violation: the new request is refused and the old
            // card is retired, so neither copy can be authorized by a stale click.
            if (retireByWireId(wireId)) {
                refuseUnsupported(wireId, "session/request_permission (reused id)");
                return;
            }
            pendingPermissions.put(key, new PendingPermission(bound, List.copyOf(ids), wireId, instance, turn));
            permissionPublications.add(handedOff);
        }
        try {
            // If withdrawal wins before handoff, omit the request. If it wins after this check,
            // the captured handoff orders this publication before cancel completion / terminal.
            if (!acceptingPermissions || turnGeneration.get() != turn) {
                synchronized (pendingPermissions) { pendingPermissions.remove(key); }
                refuseUnsupported(wireId, "session/request_permission (turn ended)");
                return;
            }
            publish(signal);
        } finally {
            synchronized (pendingPermissions) { permissionPublications.remove(handedOff); }
            // A reentrant sink can request cancel or deliver a terminal. Never await that sink's
            // own handoff, and never invoke its continuations under the pending monitor.
            handedOff.complete(null);
        }
    }

    /**
     * Match the complete JSON reference across persistence. JSON has no Java integer node width:
     * an instance written as LongNode(1) can be read back as IntNode(1). Parsing both map keys and
     * lookups with the same mapper removes that representation difference without dropping any fields
     * or conflating a numeric RPC id with a string id. The original wire id stays in PendingPermission.
     */
    private static JsonNode permissionKey(JsonNode reference) {
        return JSON.readTree(reference.toString());
    }

    /** The same projected signal with the composite reference in place of the bare wire id. */
    private AgentSignal withReference(AgentSignal signal, JsonNode reference) {
        ObjectNode payload = ((ObjectNode) signal.payload()).deepCopy();
        payload.set("nativeRef", reference);
        return new AgentSignal(signal.type(), signal.owner(), signal.occurredAt(), payload);
    }

    /** Retires any pending request that arrived with this wire id; returns true when one was retired. */
    private boolean retireByWireId(JsonNode wireId) {
        boolean retired = false;
        var keys = new java.util.ArrayList<>(pendingPermissions.keySet());
        for (JsonNode key : keys) {
            PendingPermission pending = pendingPermissions.get(key);
            if (pending != null && pending.wireId().equals(wireId)) {
                pendingPermissions.remove(key);
                retired = true;
            }
        }
        return retired;
    }

    /** Revokes permissions under the pending monitor; this does not settle a prompt. */
    private void withdrawPermissions() {
        acceptingPermissions = false;
        turnGeneration.incrementAndGet();
        pendingPermissions.clear();
    }

    /** Snapshot of handoffs already admitted. Caller holds pendingPermissions; no waiting occurs. */
    private CompletableFuture<Void> permissionHandoffs() {
        return CompletableFuture.allOf(permissionPublications.toArray(CompletableFuture[]::new));
    }

    /** An unknown write remains owned and cannot silently enable another prompt. */
    private void promptWriteFailed(long owner) {
        synchronized (pendingPermissions) {
            if (activePromptOwner == owner && !promptSettled) withdrawPermissions();
        }
    }

    /** Only completion wrappers are removed; native RPC errors retain their safe numeric classification. */
    private static Throwable responseFailure(Throwable failure) {
        while ((failure instanceof java.util.concurrent.CompletionException
                || failure instanceof java.util.concurrent.ExecutionException) && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }

    /** Publish this prompt's result after earlier decision handoffs, then make its slot reusable. */
    private void terminal(long owner, String correlationId, JsonNode result, Throwable failure) {
        Throwable cause = responseFailure(failure);
        boolean settled = cause == null || cause instanceof DshTransport.DshProtocolException;
        CompletableFuture<Void> handedOff;
        CompletableFuture<Void> published = new CompletableFuture<>();
        synchronized (pendingPermissions) {
            if (activePromptOwner != owner || promptSettled || closed || promptTransportEnded) return;
            withdrawPermissions();
            handedOff = permissionHandoffs();
            terminalPublication = published;
        }
        handedOff.thenRun(() -> {
            try {
                if (cause instanceof DshTransport.DshProtocolException protocol) {
                    publish(profile.turnFailed(correlationId, "native_rpc_error:" + protocol.rpcCode()));
                } else if (cause == null) {
                    JsonNode stopReason = result == null ? null : result.path("stopReason");
                    publish(profile.turnTerminal(
                        stopReason != null && stopReason.isString() ? stopReason.asString() : null, correlationId));
                }
            } finally {
                synchronized (pendingPermissions) {
                    if (settled && activePromptOwner == owner && !closed && !promptTransportEnded) {
                        promptSettled = true;
                        activePromptOwner = -1;
                    }
                    if (terminalPublication == published) terminalPublication = null;
                }
                published.complete(null);
            }
        });
    }

    private void refuseUnsupported(JsonNode nativeRef, String method) {
        try {
            transport.replyError(nativeRef, METHOD_NOT_SUPPORTED,
                "Method is not supported by this client: " + boundedMethod(method));
        } catch (RuntimeException alreadyAnswered) {
            // A duplicate or consumed id is not ours to answer twice.
        }
    }

    /** Publishes one signal, surviving a sink that throws: the transport and pending invalidation still run. */
    private void publish(AgentSignal signal) {
        try {
            sink.accept(DriverSignal.of(signal));
        } catch (RuntimeException sinkFailed) {
            System.getLogger(DshDriver.class.getName()).log(System.Logger.Level.WARNING,
                "signal sink rejected a " + signal.type() + " signal; the driver keeps the run recoverable");
        }
    }

    private void closedSignal(EofState eof) {
        try {
            if (closedSignalled.compareAndSet(false, true)) sink.accept(DriverSignal.closed(eof));
        } catch (RuntimeException sinkFailed) {
            // The end of the stream is decided here, not by the consumer: a throwing sink cannot keep any
            // pending request answerable or any control stage waiting.
            System.getLogger(DshDriver.class.getName()).log(System.Logger.Level.WARNING,
                "signal sink rejected the stream-end fact; the transport is still finalised");
        }
    }

    /**
     * The transport ended: no answer can arrive any more, so nothing stays answerable and no control
     * request keeps waiting.
     *
     * <p>The end is published once (as the stream's own fact), the pending permissions are dropped, and the
     * transport fails every in-flight control future. This runs on the reader thread, so it never joins or
     * closes the pump itself — the driver's {@link #close()} does that from its own caller.
     */
    private void streamEnded(EofState eof) {
        // Cleanup first: a sink that throws while receiving the end fact must not leave a pending request
        // answerable or a control stage waiting on an answer that can never arrive.
        CompletableFuture<Void> handedOff;
        synchronized (pendingPermissions) {
            promptTransportEnded = true;
            promptSettled = false;
            activePromptOwner = -1;
            withdrawPermissions();
            handedOff = permissionHandoffs();
            if (terminalPublication != null)
                handedOff = CompletableFuture.allOf(handedOff, terminalPublication);
        }
        // Transport cleanup remains immediate; only the signal handoff follows already admitted facts.
        transport.close();
        handedOff.thenRun(() -> closedSignal(eof));
    }

    private static String reference(JsonNode rpcId) {
        return rpcId == null || rpcId.isNull() ? null : rpcId.asString();
    }

    private static String boundedMethod(String method) {
        String value = method == null ? "unknown" : method;
        return value.length() > MAX_DETAIL_CHARS ? value.substring(0, MAX_DETAIL_CHARS) : value;
    }

    private static String ioFailure(Throwable failure) {
        String kind = failure == null ? "unknown" : failure.getClass().getSimpleName();
        return "local_io_error:" + (kind.isBlank() ? "unknown" : kind);
    }

    private static String detail(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank()
            ? failure.getClass().getSimpleName()
            : (message.length() > MAX_DETAIL_CHARS ? message.substring(0, MAX_DETAIL_CHARS) : message);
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
