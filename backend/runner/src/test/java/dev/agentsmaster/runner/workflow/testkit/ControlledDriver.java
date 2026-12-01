package dev.agentsmaster.runner.workflow.testkit;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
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
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Test-only protocol double for the AgentDriver seam.
 *
 * <p>It is intentionally not a fake CLI: it never parses a vendor frame and never derives an end reason.
 * It publishes exactly the normalized signals a real driver would publish and returns the configured
 * {@link DeliveryEvidence}. That keeps the fixture honest about the distinction the design cares about:
 * a native ACK is protocol admission, not a business acceptance.
 *
 * <p>The fixture exposes only facts a real driver can expose: submit/answer/interrupt calls, the typed
 * native reference it was given, the signals it published, and whether a terminal/close frame was
 * dropped. Database facts (DISpatch row, receipt, UNKNOWN) are asserted elsewhere; this class must never
 * pretend to know them.
 */
public final class ControlledDriver implements AgentDriver {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Which native terminal, if any, the scripted turn publishes. */
    public enum Terminal {
        COMPLETED(AgentSignalType.TURN_COMPLETED),
        FAILED(AgentSignalType.TURN_FAILED),
        INTERRUPTED(AgentSignalType.TURN_INTERRUPTED),
        NONE(null);

        private final AgentSignalType type;

        Terminal(AgentSignalType type) { this.type = type; }

        AgentSignalType type() { return type; }
    }

    private final RuntimeIo io;
    private volatile AgentSignalSink sink;
    private final FaultController faults;
    private final MutableClock clock;

    private final List<TurnIntent> submitted = new CopyOnWriteArrayList<>();
    private final List<JsonNode> answerReferences = new CopyOnWriteArrayList<>();
    private final List<JsonNode> answers = new CopyOnWriteArrayList<>();
    private final AtomicInteger submitCount = new AtomicInteger();
    private final AtomicInteger answerCount = new AtomicInteger();
    private final AtomicInteger interruptCount = new AtomicInteger();
    private final AtomicInteger closeCount = new AtomicInteger();
    private final AtomicInteger terminalPublishes = new AtomicInteger();
    private final AtomicInteger terminalDrops = new AtomicInteger();

    private volatile DeliveryEvidence submitEvidence = DeliveryEvidence.nativeAck("controlled-turn-1");
    private volatile DeliveryEvidence answerEvidence = DeliveryEvidence.written("controlled-answer-1");
    private volatile InterruptResult interruptResult = InterruptResult.requested("controlled-cancel-1");
    private volatile Terminal terminal = Terminal.COMPLETED;
    private volatile boolean emitTurnStarted = true;
    private volatile boolean emitText = true;
    private volatile boolean closeAfterTerminal = true;
    private volatile boolean closeWhenTerminalDropped = true;
    private volatile boolean dropClose = false;
    private volatile boolean submitThrowsAfterWrite = false;
    private volatile boolean askQuestionOnSubmit = false;
    private volatile JsonNode questionNativeRef;
    private volatile String questionText = "Controlled question";

    public ControlledDriver(RuntimeIo io, AgentSignalSink sink, FaultController faults, MutableClock clock) {
        this.io = Objects.requireNonNull(io, "io");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.faults = Objects.requireNonNull(faults, "faults");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override public CompletionStage<DriverHandshake> initialize() {
        return CompletableFuture.completedFuture(
            new DriverHandshake("controlled", "controlled/1", "controlled-1.0.0", List.of("model-1"), "model-1"));
    }

    @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
        var applied = new DriverSession.Applied(request.model(), request.approvalPolicy(), request.sandbox(),
            request.model() != null || request.approvalPolicy() != null || request.sandbox() != null);
        return CompletableFuture.completedFuture(new DriverSession("controlled-session-1", applied));
    }

    @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
        submitCount.incrementAndGet();
        submitted.add(intent);
        faults.hit(FaultPoint.DRIVER_SUBMIT_ENTERED);
        faults.hit(FaultPoint.DRIVER_BEFORE_WRITE);

        if (emitTurnStarted) {
            publish(AgentSignalType.TURN_STARTED,
                JSON.createObjectNode().put("nativeTurnId", "controlled-turn-1").put("source", "controlled"));
        }
        if (emitText) {
            publish(AgentSignalType.TEXT_DELTA,
                JSON.createObjectNode().put("text", "controlled answer").put("messageId", "controlled-message-1"));
        }
        if (askQuestionOnSubmit) publishDecisionRequest(questionNativeRef, questionText);

        faults.hit(FaultPoint.DRIVER_AFTER_WRITE);
        if (submitThrowsAfterWrite) {
            // The bytes were written but the caller loses the receipt. This is T4's "write happened,
            // evidence did not reach the journal" shape; the dispatcher must treat it as UNKNOWN and
            // must not submit a second turn.
            throw new IllegalStateException("controlled write completed but submit receipt was lost");
        }
        faults.hit(FaultPoint.DRIVER_BEFORE_SUBMIT_RETURN);
        return CompletableFuture.completedFuture(submitEvidence);
    }

    @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
        answerCount.incrementAndGet();
        answerReferences.add(nativeRef == null ? null : nativeRef.deepCopy());
        answers.add(answer == null ? null : answer.deepCopy());
        faults.hit(FaultPoint.DRIVER_ANSWER_BEFORE_WRITE);
        faults.hit(FaultPoint.DRIVER_ANSWER_AFTER_WRITE);
        return CompletableFuture.completedFuture(answerEvidence);
    }

    @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
        return CompletableFuture.completedFuture(null);
    }

    @Override public CompletionStage<InterruptResult> interrupt() {
        interruptCount.incrementAndGet();
        faults.hit(FaultPoint.DRIVER_INTERRUPT_ENTERED);
        faults.hit(FaultPoint.DRIVER_INTERRUPT_RETURNED);
        // requested() is not proof of stopping; only the supervisor can prove that.
        return CompletableFuture.completedFuture(interruptResult);
    }

    @Override public CompletionStage<Void> prepareClose() {
        return CompletableFuture.completedFuture(null);
    }

    @Override public void close() {
        closeCount.incrementAndGet();
    }

    /**
     * Publishes a native question with the exact JSON reference type the protocol used. A numeric
     * {@code 0} and a string {@code "0"} must remain distinguishable all the way to answer().
     */
    public void publishDecisionRequest(JsonNode nativeRef, String question) {
        if (nativeRef == null) throw new IllegalArgumentException("nativeRef is required for a controlled question");
        ObjectNode payload = JSON.createObjectNode()
            .put("kind", "question")
            .put("question", question == null ? "Controlled question" : question);
        payload.set("nativeRef", nativeRef.deepCopy());
        payload.set("options", JSON.createArrayNode()
            .add(JSON.createObjectNode().put("optionId", "allow-once").put("label", "Allow once")));
        publish(AgentSignalType.DECISION_REQUEST, payload);
    }

    /**
     * Publishes the scripted terminal and the transport's clean close. A DROP at
     * {@link FaultPoint#DRIVER_TERMINAL_BEFORE_PUBLISH} omits only the native terminal; the clean close
     * still happens unless {@link #dropClose} is set, which models "callback lost, stream ended".
     */
    public void publishTerminal() {
        FaultController.Decision decision = faults.hit(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH);
        if (decision.action() == FaultController.Action.DROP) {
            terminalDrops.incrementAndGet();
            if (closeWhenTerminalDropped && !dropClose) sink.accept(DriverSignal.closed(EofState.CLEAN));
            return;
        }
        if (terminal != Terminal.NONE) {
            publish(terminal.type(), JSON.createObjectNode()
                .put("nativeTurnId", "controlled-turn-1")
                .put("detail", terminal.name().toLowerCase()));
            terminalPublishes.incrementAndGet();
        }
        faults.hit(FaultPoint.DRIVER_TERMINAL_AFTER_PUBLISH);
        if (closeAfterTerminal && !dropClose) sink.accept(DriverSignal.closed(EofState.CLEAN));
    }

    /** Ends the stream without publishing a native terminal: the callback-loss fixture. */
    public void closeWithoutTerminal() {
        terminal = Terminal.NONE;
        publishTerminal();
    }

    private void publish(AgentSignalType type, JsonNode payload) {
        sink.accept(DriverSignal.of(new AgentSignal(type, SignalOwner.DRIVER, clock.instant(), payload)));
    }

    public RuntimeIo io() { return io; }
    public void bindSink(AgentSignalSink sink) { this.sink = Objects.requireNonNull(sink, "sink"); }

    public List<TurnIntent> submitted() { return List.copyOf(submitted); }
    public List<JsonNode> answerReferences() { return List.copyOf(answerReferences); }
    public List<JsonNode> answers() { return List.copyOf(answers); }
    public int submitCount() { return submitCount.get(); }
    public int answerCount() { return answerCount.get(); }
    public int interruptCount() { return interruptCount.get(); }
    public int closeCount() { return closeCount.get(); }
    public int terminalPublishes() { return terminalPublishes.get(); }
    public int terminalDrops() { return terminalDrops.get(); }

    public ControlledDriver submitEvidence(DeliveryEvidence evidence) {
        this.submitEvidence = Objects.requireNonNull(evidence, "evidence");
        return this;
    }

    public ControlledDriver answerEvidence(DeliveryEvidence evidence) {
        this.answerEvidence = Objects.requireNonNull(evidence, "evidence");
        return this;
    }

    public ControlledDriver interruptResult(InterruptResult result) {
        this.interruptResult = Objects.requireNonNull(result, "result");
        return this;
    }

    public ControlledDriver terminal(Terminal terminal) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
        return this;
    }

    public ControlledDriver emitTurnStarted(boolean emit) { this.emitTurnStarted = emit; return this; }
    public ControlledDriver emitText(boolean emit) { this.emitText = emit; return this; }
    public ControlledDriver closeAfterTerminal(boolean close) { this.closeAfterTerminal = close; return this; }
    public ControlledDriver closeWhenTerminalDropped(boolean close) {
        this.closeWhenTerminalDropped = close;
        return this;
    }
    public ControlledDriver dropClose(boolean drop) { this.dropClose = drop; return this; }
    public ControlledDriver submitThrowsAfterWrite(boolean throwsAfterWrite) {
        this.submitThrowsAfterWrite = throwsAfterWrite;
        return this;
    }
    public ControlledDriver askQuestionOnSubmit(JsonNode nativeRef, String question) {
        this.askQuestionOnSubmit = true;
        this.questionNativeRef = nativeRef == null ? null : nativeRef.deepCopy();
        this.questionText = question;
        return this;
    }
}
