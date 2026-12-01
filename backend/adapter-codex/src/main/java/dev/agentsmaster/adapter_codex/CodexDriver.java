package dev.agentsmaster.adapter_codex;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.SignalOwner;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Codex {@code app-server} state machine over pipes the supervisor already owns.
 *
 * <p>The driver starts nothing and persists nothing: it reads whole NDJSON frames from stdout, projects
 * them through {@link CodexProfile}, and publishes what it understood to the sink. Everything it decides
 * is derived from a native frame, so a run's timeline can always be traced back to something the CLI
 * actually said.
 *
 * <p>Three disciplines are worth naming because they are easy to lose in a refactor:
 * <ul>
 *   <li>One session per driver, one turn per run. A second {@code submit} is refused instead of being
 *       sent, because a duplicated turn duplicates its side effects.</li>
 *   <li>{@code TURN_STARTED} is published once, when {@code turn/start} is acknowledged — not when the
 *       CLI's own {@code turn/started} notification arrives, which also fires for a resumed turn.</li>
 *   <li>The end of stdout is reported exactly once, as {@link DriverSignal.Closed}, and it never implies a
 *       terminal.</li>
 * </ul>
 */
public final class CodexDriver implements AgentDriver {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Control requests have their own ceiling: a stalled CLI must fail the caller, not hang it. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(25);
    private static final int MAX_ID_CHARS = 200;
    /** A menu is pages, not a stream: this bounds a cursor the CLI repeats instead of ending. */
    private static final int MAX_MODEL_PAGES = 10;
    private static final String CLIENT_NAME = "agentsmaster";
    private static final String CLIENT_VERSION = "0.1.0";

    private final AgentSignalSink sink;
    private final CodexProfile profile;
    private final CodexRequestRouter router;
    private final LinePump stdout;
    private final StderrTail stderr;

    private final AtomicBoolean ended = new AtomicBoolean();
    private final AtomicBoolean closing = new AtomicBoolean();
    private volatile CompletableFuture<DriverHandshake> handshake;
    private volatile String nativeThread;
    private volatile String nativeTurn;
    /** The effort the frozen selection asked for, kept for {@code turn/start}; null leaves the CLI's own. */
    private volatile String requestedEffort;
    /**
     * The assistant phase each message declared, for the current turn.
     *
     * <p>It lives here rather than in {@link CodexProfile} because the profile is shared by every driver the
     * provider creates, while a phase belongs to one message of one turn. Only the reader thread touches
     * it, and {@link CodexProfile#observeMessagePhase} keeps it bounded.
     */
    private final Map<String, String> messagePhases = new LinkedHashMap<>();
    private final Map<String, String> turnMessagePhases = new LinkedHashMap<>();
    /** The version the handshake reported, recorded beside the catalog it produced. */
    private volatile String cliVersion;
    private boolean opened;
    private boolean submitted;
    /**
     * Attaches the driver to an already-started process.
     *
     * <p>The readers start here rather than in a separate {@code start()} so a driver is never in a state
     * where a frame can be written but not read; the process itself is owned by the supervisor.
     */
    public CodexDriver(RuntimeIo io, AgentSignalSink sink) {
        this(io, sink, new CodexProfile());
    }

    CodexDriver(RuntimeIo io, AgentSignalSink sink, CodexProfile profile) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.router = new CodexRequestRouter(io.stdin(), this::publish, REQUEST_TIMEOUT);
        this.stdout = new LinePump(io.stdout(), "codex-stdout", new LinePump.Handler() {
            @Override public void line(String line) { router.receive(line); }

            @Override public void failed(RuntimeException failure) { router.close(); }

            @Override public void ended(boolean clean) { onEnd(clean); }
        });
        this.stderr = new StderrTail(io.stderr());
        this.stdout.start();
        this.stderr.start();
    }

    @Override
    public synchronized CompletionStage<DriverHandshake> initialize() {
        if (handshake != null) return handshake;
        ObjectNode params = JSON.createObjectNode();
        params.set("clientInfo", JSON.createObjectNode().put("name", CLIENT_NAME).put("version", CLIENT_VERSION));
        params.set("capabilities", JSON.createObjectNode().put("experimentalApi", false));
        handshake = router.request("initialize", params)
            .thenCompose(result -> router.notify("initialized").thenApply(ignored -> result))
            .thenApply(result -> {
                cliVersion = profile.cliVersion(result);
                return new DriverHandshake(CodexProfile.PROVIDER_ID, profile.protocolVersion(result),
                    cliVersion, profile.models(result), profile.defaultModel(result));
            });
        return handshake;
    }

    @Override
    public CompletionStage<DriverSession> openSession(SessionRequest request) {
        Objects.requireNonNull(request, "request");
        ObjectNode params = profile.threadParams(request);
        synchronized (this) {
            if (opened) throw new IllegalStateException("A driver opens exactly one session");
            opened = true;
            requestedEffort = request.thoughtLevel();
        }
        String method = request.resume() ? "thread/resume" : "thread/start";
        return initialize().thenCompose(ignored -> router.request(method, params))
            .thenApply(result -> bind(request, result, null));
    }

    /**
     * Asks the same connection what models it has ({@code model/list}), following every page.
     *
     * <p>The app-server initialize result does not enumerate models (see the upstream reference in {@code protocols/public/manifest.json}), so this is the
     * only honest source. It is a separate call so opening a session stays one round trip; the dispatcher
     * records the answer beside the native session and never fails the run for it.
     *
     * <p>{@code nextCursor} pages the menu, so a list that fits one answer is read once and a longer one is
     * read to its end: a picker that silently stopped at the first page would present a shorter menu than
     * the CLI offers. {@link #MAX_MODEL_PAGES} bounds a cursor loop, because a CLI repeating a cursor must
     * end the observation rather than keep the caller busy.
     */
    @Override
    public CompletionStage<DriverSession.Catalog> catalog() {
        return modelListPages(null, new java.util.ArrayList<>(), 0)
            .thenApply(pages -> profile.catalogFromModelList(pages, cliVersion))
            .exceptionally(failure -> null);
    }

    private CompletionStage<java.util.List<JsonNode>> modelListPages(String cursor,
                                                                     java.util.List<JsonNode> pages, int depth) {
        if (depth >= MAX_MODEL_PAGES) return CompletableFuture.completedFuture(pages);
        ObjectNode params = profile.modelListParams();
        if (cursor != null) params.put("cursor", cursor);
        return router.request("model/list", params).thenCompose(result -> {
            if (result == null) return CompletableFuture.completedFuture(pages);
            pages.add(result);
            String next = boundedId(result.get("nextCursor"));
            return next == null ? CompletableFuture.completedFuture(pages)
                : modelListPages(next, pages, depth + 1);
        });
    }

    @Override
    public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
        Objects.requireNonNull(intent, "intent");
        ObjectNode params = profile.turnParams(intent, requestedEffort);
        synchronized (this) {
            if (submitted) throw new IllegalStateException("A run admits exactly one turn");
            String thread = nativeThread;
            if (thread == null) throw new IllegalStateException("No native session is open");
            if (!thread.equals(intent.nativeSessionId()))
                throw new IllegalArgumentException("The turn is not bound to the open native session");
            submitted = true;
        }
        return router.request("turn/start", params).handle((result, failure) -> {
            if (failure == null) {
                String turnId = boundedId(result.path("turn").path("id"));
                if (turnId == null)
                    return DeliveryEvidence.unknown("turn/start answered without a native turn id");
                nativeTurn = turnId;
                publishTurnStarted(turnId);
                return DeliveryEvidence.nativeAck(turnId);
            }
            Throwable cause = rootCause(failure);
            if (cause instanceof CodexRequestRouter.Refused) return DeliveryEvidence.refused(cause.getMessage());
            return DeliveryEvidence.unknown(reasonOf(cause));
        });
    }

    @Override
    public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
        String reference = nativeKey(nativeRef);
        // The canonical answer already carries everything the native reply needs; nothing about the
        // original request has to be replayed here.
        JsonNode encoded = profile.decisionAnswer(nativeRef, answer);
        return router.reply(reference, encoded).thenApply(ignored -> DeliveryEvidence.written(reference));
    }

    @Override
    public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
        String reference = nativeKey(nativeRef);
        if (message == null || message.isBlank()) throw new IllegalArgumentException("A rejection needs a message");
        return router.replyError(reference, code, message);
    }

    @Override
    public CompletionStage<InterruptResult> interrupt() {
        String turn = nativeTurn;
        String thread = nativeThread;
        if (turn == null || thread == null)
            return CompletableFuture.completedFuture(InterruptResult.unsupported("no turn is running"));
        return router.request("turn/interrupt", JSON.createObjectNode().put("threadId", thread).put("turnId", turn))
            .thenApply(ignored -> InterruptResult.requested(turn));
    }

    @Override
    public void close() {
        closing.set(true);
        router.close();
        stdout.close();
        stderr.close();
    }

    /** The last resort for a caller that needs the child's own words about a failure. */
    public String diagnosticTail() { return stderr.joined(20); }

    private void publish(JsonNode envelope) {
        // Projection first, phase bookkeeping second: a completed item is compared against what was known
        // *before* this frame, which is how a boundary that states a new phase knows it must publish it.
        InboundProjection.Outcome outcome = InboundProjection.project(envelope,
            frame -> profile.normalize(frame, messagePhases));
        profile.observeMessagePhase(envelope, messagePhases);
        String textTurn = matchingTextTurn(envelope);
        if (textTurn != null) profile.observeMessagePhase(envelope, turnMessagePhases);
        if (outcome instanceof InboundProjection.Signal published) {
            AgentSignal signal = published.signal();
            sink.accept(DriverSignal.of(proveTextTurn(signal, textTurn)));
            // A finished turn can no longer be interrupted; keep "is a turn running" honest.
            if (isTerminal(signal.type())) nativeTurn = null;
        } else if (outcome instanceof InboundProjection.Unsupported unsupported) {
            // An unsupported request must be answered, not dropped: the CLI is blocked on this id.
            refuse(unsupported.nativeRef(), "-32601", "Method not found: " + unsupported.method());
        } else if (outcome instanceof InboundProjection.Invalid invalid) {
            refuse(invalid.nativeRef(), "-32602", "Invalid params: " + invalid.reason());
        } else if (outcome instanceof InboundProjection.Failed failed) {
            // Our fault, not the CLI's: say so, and keep the diagnostic in the workbench's own log.
            System.getLogger(CodexDriver.class.getName()).log(System.Logger.Level.WARNING,
                "native request could not be projected: " + failed.method(), new IllegalStateException(failed.reason()));
            refuse(failed.nativeRef(), "-32603", "Internal error");
        }
        // Ignored: a notification that carries nothing public, and nobody is waiting for a reply.
    }

    private String matchingTextTurn(JsonNode envelope) {
        String turn = nativeTurn;
        JsonNode params = envelope.path("params");
        return turn != null && turn.equals(boundedId(params.path("turnId")))
            && Objects.equals(nativeThread, boundedId(params.path("threadId"))) ? turn : null;
    }

    private AgentSignal proveTextTurn(AgentSignal signal, String turn) {
        if (turn == null || signal.type() != AgentSignalType.TEXT_DELTA) return signal;
        var payload = (ObjectNode) signal.payload().deepCopy();
        String messageId = boundedId(payload.path("messageId"));
        if (messageId == null || !Objects.equals(turnMessagePhases.get(messageId), payload.path("phase").asString(null)))
            return signal;
        payload.put("manifestTurnId", turn);
        if (payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > AgentSignal.MAX_PAYLOAD_BYTES)
            return signal;
        return new AgentSignal(signal.type(), signal.owner(), signal.occurredAt(), payload);
    }

    /**
     * Answers one native request with an error.
     *
     * <p>The write is asynchronous, so the failure that matters is the future's: an error reply that never
     * reached the CLI leaves the turn blocked on a reply that will never arrive. {@link #failTransport}
     * therefore reports the stream as truncated once — the executor's ordinary end-of-stream path settles
     * the run — instead of closing the transport silently, which would publish nothing at all.
     */
    private void refuse(JsonNode nativeRef, String code, String message) {
        try {
            router.replyError(nativeRef.toString(), code, message)
                .whenComplete((ignored, failure) -> {
                    if (failure != null) failTransport();
                });
        } catch (RuntimeException unwritable) {
            failTransport();
        }
    }

    /**
     * The turn cannot continue: the error reply was not written, so this driver reports a truncated end.
     *
     * <p>An explicit {@code Closed} is published on purpose. {@link #close()} alone publishes nothing
     * (the workbench's own shutdown is not an observation about the child), so a run whose only remaining
     * evidence is "we could not answer" would otherwise wait for a terminal that can never come.
     */
    private void failTransport() {
        if (ended.compareAndSet(false, true))
            sink.accept(DriverSignal.closed(EofState.TRUNCATED));
        close();
    }

    private static boolean isTerminal(AgentSignalType type) {
        return type == AgentSignalType.TURN_COMPLETED || type == AgentSignalType.TURN_FAILED
            || type == AgentSignalType.TURN_INTERRUPTED;
    }

    private void publishTurnStarted(String turnId) {
        ObjectNode payload = JSON.createObjectNode().put("nativeTurnId", turnId)
            .put("nativeThreadId", nativeThread).put("manifestTurnId", turnId);
        sink.accept(DriverSignal.of(new AgentSignal(AgentSignalType.TURN_STARTED, SignalOwner.DRIVER,
            Instant.now(), payload)));
    }

    /**
     * Reports the stream's end, once.
     *
     * <p>A reader that reached the last line observed a clean end; one that failed mid-stream observed a
     * truncated one. An intentional {@link #close()} is not an observation about the child at all, so it
     * publishes nothing and the executor keeps {@link EofState#UNKNOWN} rather than crediting the
     * workbench's own shutdown with a clean end.
     */
    private void onEnd(boolean clean) {
        router.close();
        if (closing.get()) return;
        if (ended.compareAndSet(false, true))
            sink.accept(DriverSignal.closed(clean ? EofState.CLEAN : EofState.TRUNCATED));
    }

    /**
     * Binds the receipt, refusing anything that would silently replace the requested session.
     *
     * <p>A resume that came back with another id is the one failure worth being loud about: continuing in a
     * fresh thread while presenting it as the old one would fabricate the identity the user asked for.
     */
    private DriverSession bind(SessionRequest request, JsonNode result, DriverSession.Catalog catalog) {
        String id = boundedId(result.path("thread").path("id"));
        if (id == null) throw new IllegalStateException("Native thread binding rejected: no usable thread id");
        if (request.resume() && !id.equals(request.nativeSessionId()))
            throw new IllegalStateException("Native thread binding rejected: resume opened another thread");
        nativeThread = id;
        return new DriverSession(id, applied(request, result), catalog);
    }

    /**
     * Reads only what the receipt carried.
     *
     * <p>{@code verified} needs at least one comparable field: a receipt that answered nothing is
     * unobserved, not confirmed. The sandbox is compared through the documented mode/policy-type
     * normalization because the request carries a mode string and the receipt a policy {@code type}.
     *
     * <p>The thinking effort is read from the receipt, never from the request: {@code reasoningEffort} is
     * the field the pinned schema reports, and a receipt that only echoes the applied {@code config} is
     * read from there. When neither names one, {@code thoughtLevel} stays null — "the CLI did not say" is
     * a different fact from "the CLI applied what we asked", and only the receipt may fill the first one.
     */
    private static DriverSession.Applied applied(SessionRequest request, JsonNode result) {
        String model = text(result, "model");
        String approval = text(result, "approvalPolicy");
        String sandbox = text(result.path("sandbox"), "type");
        String thoughtLevel = text(result, "reasoningEffort");
        if (thoughtLevel == null) thoughtLevel = text(result.path("config"), "model_reasoning_effort");
        boolean comparable = false;
        boolean matched = true;
        if (request.model() != null) {
            comparable = true;
            matched &= request.model().equals(model);
        }
        if (request.approvalPolicy() != null) {
            comparable = true;
            matched &= request.approvalPolicy().equals(approval);
        }
        if (request.sandbox() != null) {
            comparable = true;
            matched &= ApprovalMode.normalizeSandbox(request.sandbox())
                .equals(ApprovalMode.normalizeSandbox(sandbox));
        }
        if (request.thoughtLevel() != null) {
            comparable = true;
            matched &= request.thoughtLevel().equals(thoughtLevel);
        }
        return new DriverSession.Applied(model, approval, sandbox, comparable && matched, thoughtLevel);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    private static String boundedId(JsonNode id) {
        if (id == null || !id.isString()) return null;
        String value = id.asString();
        return value.isBlank() || value.length() > MAX_ID_CHARS ? null : value;
    }

    /**
     * The router's own key for a pending native request.
     *
     * <p>{@link JsonNode#toString()} is exactly the key the router stored, which is what keeps a numeric
     * {@code 101} from answering a string {@code "101"}.
     */
    private static String nativeKey(JsonNode nativeRef) {
        if (nativeRef == null || !(nativeRef.isString() || nativeRef.isIntegralNumber()))
            throw new IllegalArgumentException("A typed native request reference is required");
        return nativeRef.toString();
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
            && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }

    private static String reasonOf(Throwable cause) {
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }
}
