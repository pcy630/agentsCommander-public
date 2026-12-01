package dev.agentsmaster.runtime.provider;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.Mapped;
import dev.agentsmaster.adapter_api.Normalizer;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.runtime.RuntimeIo;
import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The protocol half of the third-provider drill: an echo CLI whose frames arrive on a method call.
 *
 * <p>It exists to prove a boundary, so it is written the way a real driver must be: it owns no pipe
 * thread here (a real one reads {@code io.stdout()}), it never touches the database, and it never decides
 * an end reason. Everything it understands is published through the {@link AgentSignalSink} it was
 * constructed with, and the transport's own end is a separate {@link DriverSignal.Closed}.
 *
 * <p>{@link #feed} is the test seam that stands in for "a frame arrived from stdout". A real provider
 * would call it from its reader loop.
 */
public final class EchoDriver implements AgentDriver {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Every frame the fixture refuses is counted, so a test can tell "ignored" from "lost". */
    private final AtomicInteger droppedFrames = new AtomicInteger();

    private final RuntimeIo io;
    private final AgentSignalSink sink;
    private final EchoNormalizer normalizer;
    private final Clock clock;
    private String nativeSessionId;
    private boolean closed;

    public EchoDriver(RuntimeIo io, AgentSignalSink sink, Clock clock) {
        this.io = Objects.requireNonNull(io, "io");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.normalizer = new EchoNormalizer(clock);
    }

    /** One native frame in; zero or one normalized signal out. A drop is counted, never signalled. */
    public void feed(JsonNode frame) {
        if (normalizer.take(frame) instanceof Mapped mapped) {
            sink.accept(DriverSignal.of(mapped.signal()));
        } else {
            droppedFrames.incrementAndGet();
        }
    }

    /** The reader observed an orderly end of stdout. */
    public void endOfStream() {
        closed = true;
        sink.accept(DriverSignal.closed(EofState.CLEAN));
    }

    public int droppedFrames() { return droppedFrames.get(); }

    @Override public CompletionStage<DriverHandshake> initialize() {
        return CompletableFuture.completedFuture(
            new DriverHandshake("echo", "echo/1", "echo-1.0.0", java.util.List.of(), null));
    }

    @Override public CompletionStage<DriverSession> openSession(SessionRequest request) {
        if (request.resume() && !"echo-session-1".equals(request.nativeSessionId())) {
            // A resume the native side cannot satisfy fails here: pretending it continued would fabricate
            // the one fact the user cares about.
            return CompletableFuture.failedFuture(
                new IllegalStateException("unknown native session: " + request.nativeSessionId()));
        }
        nativeSessionId = "echo-session-1";
        var applied = new DriverSession.Applied(request.model(), request.approvalPolicy(), request.sandbox(),
            request.model() != null || request.approvalPolicy() != null || request.sandbox() != null);
        return CompletableFuture.completedFuture(new DriverSession(nativeSessionId, applied));
    }

    @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) {
        if (nativeSessionId == null || !nativeSessionId.equals(intent.nativeSessionId())) {
            return CompletableFuture.completedFuture(DeliveryEvidence.refused("no such session"));
        }
        sink.accept(DriverSignal.of(new AgentSignal(AgentSignalType.TURN_STARTED, SignalOwner.DRIVER,
            clock.instant(), JSON.createObjectNode().put("nativeTurnId", "echo-turn-1"))));
        return CompletableFuture.completedFuture(DeliveryEvidence.written("echo-turn-1"));
    }

    @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
        return CompletableFuture.completedFuture(DeliveryEvidence.written("answer:" + nativeRef.path("id")));
    }

    @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) {
        // The fixture has nothing to reply to; a real driver writes the protocol's own error frame.
        return CompletableFuture.completedFuture(null);
    }

    @Override public CompletionStage<InterruptResult> interrupt() {
        return CompletableFuture.completedFuture(InterruptResult.requested("echo-cancel-1"));
    }

    @Override public void close() {
        // The process group belongs to the supervisor; closing the transport is this driver's whole job.
        closed = true;
    }

    public boolean isClosed() { return closed; }

    /** Exposed so a test can assert the fixture never reads the pipes it does not own. */
    public RuntimeIo io() { return io; }
}
