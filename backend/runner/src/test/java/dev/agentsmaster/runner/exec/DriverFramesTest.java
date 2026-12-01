package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.SignalOwner;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.EofState;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** The bridge must add nothing: a signal keeps its type and payload, and a close keeps only its fact. */
class DriverFramesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID RUN = UUID.fromString("88888888-8888-4888-8888-888888888888");
    private static final Instant NOW = Instant.parse("2026-10-21T05:00:00Z");

    @Test
    void aSignalBecomesAFrameOfItsOwnType() {
        List<dev.agentsmaster.adapter_api.RawAgentEvent> frames = new ArrayList<>();
        var bridge = new DriverFrames(RUN, Clock.fixed(NOW, ZoneOffset.UTC), frames::add);
        bridge.accept(DriverSignal.of(new AgentSignal(AgentSignalType.TEXT_DELTA, SignalOwner.DRIVER, NOW,
            JSON.readTree("{\"text\":\"hi\",\"stream\":\"stdout\"}"))));
        assertEquals(1, frames.size());
        var frame = frames.getFirst();
        assertEquals(AgentSignalType.TEXT_DELTA.name(), frame.sourceType());
        assertEquals("hi", frame.payload().path("text").asString());
        assertEquals(RUN, frame.runtimeId());
        assertEquals(0L, frame.epoch(), "the new model has no epoch");
    }

    @Test
    void aCloseBecomesTheOneEofFrame() {
        List<dev.agentsmaster.adapter_api.RawAgentEvent> frames = new ArrayList<>();
        new DriverFrames(RUN, Clock.fixed(NOW, ZoneOffset.UTC), frames::add)
            .accept(DriverSignal.closed(EofState.TRUNCATED));
        var frame = frames.getFirst();
        assertEquals(DriverFrames.CLOSED, frame.sourceType());
        assertEquals("TRUNCATED", frame.payload().path("eofState").asString(null));
        assertEquals(NOW, frame.occurredAt());
    }
}
