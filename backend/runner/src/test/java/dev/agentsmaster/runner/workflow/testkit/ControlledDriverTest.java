package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.InterruptResult;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ControlledDriverTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-07T00:00:00Z"));
    private final FaultController faults = new FaultController(clock, Duration.ofSeconds(2));
    private final TestSupport.RecordingSink sink = new TestSupport.RecordingSink();
    private final ControlledDriver driver = new ControlledDriver(new TestSupport.NullIo(), sink, faults, clock);

    @Test
    void submitPublishesOpeningAndReturnsConfiguredEvidence() throws Exception {
        driver.submitEvidence(DeliveryEvidence.nativeAck("turn-1"));
        DeliveryEvidence evidence = driver.submit(new TurnIntent("controlled-session-1", "hello"))
            .toCompletableFuture().get(2, TimeUnit.SECONDS);

        assertEquals(DeliveryEvidence.Kind.NATIVE_ACK, evidence.kind());
        assertEquals(1, driver.submitCount());
        assertTrue(sink.types().contains(AgentSignalType.TURN_STARTED));
        assertTrue(sink.types().contains(AgentSignalType.TEXT_DELTA));
    }

    @Test
    void typedNativeReferencesSurviveQuestionAndAnswers() throws Exception {
        JsonNode numeric = JSON.createObjectNode().put("id", 0);
        JsonNode string = JSON.createObjectNode().put("id", "0");
        driver.askQuestionOnSubmit(numeric, "Which one?");
        driver.submit(new TurnIntent("controlled-session-1", "ask")).toCompletableFuture()
            .get(2, TimeUnit.SECONDS);

        JsonNode questionRef = sink.lastPayload(AgentSignalType.DECISION_REQUEST).path("nativeRef");
        assertTrue(questionRef.path("id").isNumber(), "numeric zero must stay numeric in the question");
        assertEquals(0, questionRef.path("id").intValue());

        driver.answer(numeric, JSON.createObjectNode().put("choice", "numeric"));
        driver.answer(string, JSON.createObjectNode().put("choice", "string"));
        assertEquals(2, driver.answerCount());
        assertTrue(driver.answerReferences().get(0).path("id").isNumber());
        assertTrue(driver.answerReferences().get(1).path("id").isString());
        assertNotEquals(driver.answerReferences().get(0), driver.answerReferences().get(1));
    }

    @Test
    void droppedTerminalCallbackDoesNotFabricateCompletion() {
        faults.arm(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH, FaultController.Action.DROP);
        driver.publishTerminal();

        assertEquals(1, driver.terminalDrops());
        assertEquals(0, driver.terminalPublishes());
        assertFalse(sink.types().contains(AgentSignalType.TURN_COMPLETED));
        assertInstanceOf(DriverSignal.Closed.class, sink.signals().getLast(),
            "a dropped terminal may still be followed by a clean transport close");
    }

    @Test
    void droppedTerminalHasNoSubmitAnswerOrInterruptSideEffect() {
        faults.arm(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH, FaultController.Action.DROP);
        driver.publishTerminal();

        assertEquals(0, driver.submitCount());
        assertEquals(0, driver.answerCount());
        assertEquals(0, driver.interruptCount());
        assertEquals(1, driver.terminalDrops());
        assertTrue(sink.types().isEmpty(), "only the transport close may be published");
        assertEquals(1, sink.signals().size());
        assertInstanceOf(DriverSignal.Closed.class, sink.signals().get(0));
    }

    @Test
    void armingDropAtAnUnsupportedSeamDoesNotTouchTheDriver() {
        assertThrows(IllegalArgumentException.class,
            () -> faults.arm(FaultPoint.DRIVER_BEFORE_WRITE, FaultController.Action.DROP));
        assertEquals(0, driver.submitCount());
        assertEquals(0, driver.answerCount());
        assertTrue(sink.signals().isEmpty());
    }

    @Test
    void closeWithoutTerminalPublishesOnlyTheTransportClose() {
        driver.closeWithoutTerminal();
        assertFalse(sink.types().contains(AgentSignalType.TURN_COMPLETED));
        assertInstanceOf(DriverSignal.Closed.class, sink.signals().getLast());
    }

    @Test
    void unknownAnswerEvidenceIsReturnedUnchanged() throws Exception {
        driver.answerEvidence(DeliveryEvidence.unknown("pipe closed after write"));
        DeliveryEvidence evidence = driver.answer(JSON.createObjectNode(), JSON.createObjectNode())
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertEquals(DeliveryEvidence.Kind.UNKNOWN, evidence.kind());
        assertEquals(1, driver.answerCount());
    }

    @Test
    void submitFailureAfterWriteDoesNotReturnFakeEvidence() {
        driver.submitThrowsAfterWrite(true);
        assertThrows(IllegalStateException.class,
            () -> driver.submit(new TurnIntent("controlled-session-1", "write then lose receipt")));
        assertEquals(1, driver.submitCount());
        assertTrue(sink.types().contains(AgentSignalType.TURN_STARTED));
    }

    @Test
    void interruptRequestedIsNotAStopProof() throws Exception {
        driver.interruptResult(InterruptResult.requested("cancel-1"));
        InterruptResult result = driver.interrupt().toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertTrue(result.requested());
        assertEquals(1, driver.interruptCount());
    }
}
