package dev.agentsmaster.runner.decision;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverHandshake;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An answer must reach the process that asked, and a run with no process must say so instead of guessing.
 */
class LiveDriversTest {
    private static final UUID RUN = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

    /** A driver that records the answers it was asked to write. */
    private static final class RecordingDriver implements AgentDriver {
        JsonNode answered;

        @Override public CompletionStage<DriverHandshake> initialize() { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DriverSession> openSession(SessionRequest request) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<DeliveryEvidence> submit(TurnIntent intent) { throw new UnsupportedOperationException(); }

        @Override public CompletionStage<DeliveryEvidence> answer(JsonNode nativeRef, JsonNode answer) {
            answered = answer;
            return CompletableFuture.completedFuture(DeliveryEvidence.written(nativeRef.toString()));
        }

        @Override public CompletionStage<Void> reject(JsonNode nativeRef, String code, String message) { throw new UnsupportedOperationException(); }
        @Override public CompletionStage<InterruptResult> interrupt() { throw new UnsupportedOperationException(); }
        @Override public void close() { }
    }

    private static JsonNode json(String text) { return tools.jackson.databind.json.JsonMapper.builder().build().readTree(text); }

    private static DeliveryEvidence deliver(DecisionService.Delivery delivery) throws Exception {
        return delivery.deliver(RUN, json("7"), json("{\"optionId\":\"allow-once\"}"))
            .toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test void anAnswerReachesTheBoundDriver() throws Exception {
        var drivers = new LiveDrivers();
        var driver = new RecordingDriver();
        drivers.bind(RUN, driver);
        var evidence = deliver(drivers.delivery());
        assertTrue(evidence.proven(), "the driver proved the frame was written");
        assertEquals("allow-once", driver.answered.path("optionId").asString());
    }

    @Test void aRunWithoutALiveDriverReportsUnknownRatherThanGuessing() throws Exception {
        var evidence = deliver(new LiveDrivers().delivery());
        assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind(),
            "no bound process is an unknown delivery, never a silent success");
        assertFalse(evidence.proven());
    }

    @Test void aReleasedRunNoLongerAcceptsAnswers() throws Exception {
        var drivers = new LiveDrivers();
        drivers.bind(RUN, new RecordingDriver());
        assertTrue(drivers.bound(RUN));
        drivers.release(RUN);
        assertFalse(drivers.bound(RUN));
        assertEquals(DeliveryEvidence.Kind.UNKNOWN, deliver(drivers.delivery()).kind());
    }

    @Test void oneRunIsBoundToOneDriver() {
        var drivers = new LiveDrivers();
        drivers.bind(RUN, new RecordingDriver());
        assertThrows(IllegalStateException.class, () -> drivers.bind(RUN, new RecordingDriver()));
    }
}
