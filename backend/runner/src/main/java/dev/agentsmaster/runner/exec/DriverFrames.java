package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bridge between a driver and the event pipeline: {@link DriverSignal}s in, opaque frames out.
 *
 * <p>It exists so that neither side has to know the other. A driver publishes typed signals through
 * {@link AgentSignalSink}; {@link TaskExecutor} consumes bounded frames and asks a policy what they mean.
 * This class is the only place the two meet, and it adds nothing of its own: a signal becomes a frame
 * whose {@code sourceType} is the signal's own type name, and the transport's end becomes
 * {@link #CLOSED} with the {@code eofState} fact.
 *
 * <p>{@code runtimeId} carries the run id and {@code epoch} is always zero: the new model has no epoch,
 * and using the run id keeps a frame traceable in a log without inventing a second identity.
 */
public final class DriverFrames implements AgentSignalSink {

    /** The frame type that carries "the stream ended", never an agent signal. */
    public static final String CLOSED = "driver.closed";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final UUID runId;
    private final Clock clock;
    private final Consumer<RawAgentEvent> out;

    public DriverFrames(UUID runId, Clock clock, Consumer<RawAgentEvent> out) {
        if (runId == null) throw new IllegalArgumentException("runId is required");
        this.runId = runId;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.out = out;
    }

    @Override public void accept(DriverSignal signal) {
        if (signal instanceof DriverSignal.Signal emitted) {
            var agent = emitted.signal();
            out.accept(new RawAgentEvent(runId, 0L, null, null, agent.type().name(), agent.occurredAt(),
                agent.payload()));
            return;
        }
        EofState eof = ((DriverSignal.Closed) signal).eof();
        var payload = JSON.createObjectNode().put("eofState", eof.name());
        out.accept(new RawAgentEvent(runId, 0L, null, null, CLOSED, clock.instant(), payload));
    }
}
