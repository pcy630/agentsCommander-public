package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_dsh.DshProfile;
import dev.agentsmaster.domain.RunEndReason;
import java.time.Clock;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The DSH terminal is only useful if its native reason survives the real projection chain.
 *
 * <p>This goes through the production {@link DshProfile}, the production {@link DriverFrames} bridge and the
 * production {@link SignalPolicy} allow-list rather than a hand-written frame: a field that the profile emits
 * but the policy drops is exactly the defect this test exists to catch.
 */
class DshTerminalConsumerTest {

    private final DshProfile profile = new DshProfile();
    private final SignalPolicy policy = new SignalPolicy();

    @Test void completionRetainsItsNativeReasonThroughTheRealProjection() {
        check(profile.turnTerminal("end_turn", "dsh-test-turn"), "end_turn",
            RunEndReason.COMPLETED, SignalEventTypes.TURN_COMPLETED);
    }

    @Test void cancellationRetainsItsNativeReasonThroughTheRealProjection() {
        check(profile.turnTerminal("cancelled", "dsh-test-turn"), "cancelled",
            RunEndReason.INTERRUPTED, SignalEventTypes.TURN_INTERRUPTED);
    }

    @Test void aMissingReasonDoesNotBecomeCompletion() {
        check(profile.turnTerminal(null, "dsh-test-turn"), "missing_stop_reason",
            RunEndReason.FAILED, SignalEventTypes.TURN_FAILED);
    }

    @Test void anUnknownReasonDoesNotBecomeCompletion() {
        check(profile.turnTerminal("future_reason", "dsh-test-turn"), "future_reason",
            RunEndReason.FAILED, SignalEventTypes.TURN_FAILED);
    }

    @Test void aNativeRpcCodeSurvivesWithoutRawErrorText() {
        check(profile.turnFailed("dsh-test-turn", "native_rpc_error:-32603"),
            "native_rpc_error:-32603", RunEndReason.FAILED, SignalEventTypes.TURN_FAILED);
    }

    private void check(AgentSignal source, String expected, RunEndReason reason, String eventType) {
        ObjectNode payload = (ObjectNode) source.payload().deepCopy();
        payload.put("undeclaredSyntheticField", "MUST_NOT_PERSIST");
        AgentSignal signal = new AgentSignal(source.type(), source.owner(), source.occurredAt(), payload);

        var frames = new ArrayList<RawAgentEvent>();
        new DriverFrames(UUID.randomUUID(), Clock.systemUTC(), frames::add)
            .accept(DriverSignal.of(signal));
        assertEquals(1, frames.size(), "one signal produces exactly one frame");
        RawAgentEvent frame = frames.getFirst();

        var event = policy.normalize(frame).orElseThrow();
        assertEquals(eventType, event.type());
        assertEquals(expected, event.payload().path("detail").asString(),
            "the native reason is carried by the field the settlement policy actually reads");
        assertEquals("dsh-test-turn", event.payload().path("correlationId").asString());
        assertFalse(event.payload().has("undeclaredSyntheticField"),
            "a field the allow-list does not declare is never persisted");
        assertEquals(expected, policy.nativeOutcome(frame));
        assertEquals(reason, policy.endReason(frame).orElseThrow());
        assertTrue(policy.terminal(frame));
    }
}
