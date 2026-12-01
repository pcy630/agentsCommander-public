package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.RawAgentEvent;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.domain.RunEndReason;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * What the executor is told about a frame a driver already normalized. The policy must classify by signal
 * type alone, merge only adjacent text, and project only the declared payload fields — a driver that
 * stuffed a raw vendor frame into a signal must not be able to reach the event table with it.
 */
class SignalPolicyTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID RUN = UUID.fromString("77777777-7777-4777-8777-777777777777");
    private static final Instant T0 = Instant.parse("2026-10-21T04:00:00Z");
    private final SignalPolicy policy = new SignalPolicy();

    private static RawAgentEvent frame(AgentSignalType type, String payload, Instant at) {
        return new RawAgentEvent(RUN, 0L, null, null, type.name(), at, JSON.readTree(payload));
    }

    private static RawAgentEvent text(String messageId, String text, Instant at) {
        return frame(AgentSignalType.TEXT_DELTA,
            "{\"text\":\"" + text + "\",\"stream\":\"stdout\",\"messageId\":\"" + messageId + "\"}", at);
    }

    @Test
    void terminalsAreTheThreeEndingsAndNothingElse() {
        assertTrue(policy.terminal(frame(AgentSignalType.TURN_COMPLETED, "{}", T0)));
        assertTrue(policy.terminal(frame(AgentSignalType.TURN_FAILED, "{}", T0)));
        assertTrue(policy.terminal(frame(AgentSignalType.TURN_INTERRUPTED, "{}", T0)));
        assertFalse(policy.terminal(text("m", "x", T0)));
        assertFalse(policy.terminal(frame(AgentSignalType.DECISION_REQUEST, "{}", T0)));
    }

    @Test
    void theCloseFrameIsTheOnlySourceOfAnEofFact() {
        var closed = new RawAgentEvent(RUN, 0L, null, null, DriverFrames.CLOSED, T0,
            JSON.readTree("{\"eofState\":\"CLEAN\"}"));
        assertTrue(policy.endOfStream(closed));
        assertEquals(EofState.CLEAN, policy.eofState(closed));
        assertFalse(policy.terminal(closed), "a close is not an outcome");
        assertTrue(policy.normalize(closed).isEmpty(), "the close is not an event");
        assertFalse(policy.endOfStream(frame(AgentSignalType.TURN_COMPLETED, "{}", T0)),
            "a terminal without a close is a gap, and must stay one");
    }

    @Test
    void onlyAdjacentTextOfTheSameMessageMerges() {
        var merged = policy.merge(text("m1", "Hel", T0), text("m1", "lo", T0.plusMillis(5)));
        assertNotNull(merged);
        assertEquals("Hello", merged.payload().path("text").asString());
        assertNull(policy.merge(text("m1", "a", T0), text("m2", "b", T0)), "different messages never merge");
        assertNull(policy.merge(text("m1", "a", T0), frame(AgentSignalType.TURN_COMPLETED, "{}", T0)),
            "a terminal must never be absorbed into text");
        assertNull(policy.merge(text("m1", "a", T0), frame(AgentSignalType.DECISION_REQUEST, "{}", T0)),
            "a decision must never be absorbed into text");
    }

    /**
     * A merge that ignores the phase would file a commentary tail under {@code final_answer} (or the
     * reverse), and one that ignores {@code mode} would concatenate a metadata update onto text it was only
     * meant to classify. Both are text the reader would misattribute, so the whole key has to agree.
     */
    @Test
    void aPhaseOrModeBoundaryStopsTheMerge() {
        var commentary = textPayload("m1", "Progress.", "commentary", null, T0);
        var finalAnswer = textPayload("m1", "Answer.", "final_answer", null, T0.plusMillis(1));
        assertNull(policy.merge(commentary, finalAnswer), "two phases are two statements, not one paragraph");

        var appended = textPayload("m1", "tail", null, "append", T0);
        var metadata = textPayload("m1", "", null, "metadata", T0.plusMillis(1));
        assertNull(policy.merge(appended, metadata), "a metadata update is not more text");

        var left = textPayload("m1", "a", "commentary", null, T0);
        var right = textPayload("m1", "b", "commentary", null, T0.plusMillis(1));
        var merged = policy.merge(left, right);
        assertNotNull(merged);
        assertEquals("ab", merged.payload().path("text").asString());
        assertEquals("commentary", merged.payload().path("phase").asString(),
            "the merged delta must keep the phase both halves agreed on");
    }

    private static RawAgentEvent textPayload(String messageId, String text, String phase, String mode, Instant at) {
        var payload = JSON.createObjectNode().put("text", text).put("stream", "stdout").put("messageId", messageId);
        if (phase != null) payload.put("phase", phase);
        if (mode != null) payload.put("mode", mode);
        return new RawAgentEvent(RUN, 0L, null, null, AgentSignalType.TEXT_DELTA.name(), at, payload);
    }

    /**
     * A text-free phase update has to survive projection too: the writer only keeps declared fields and only
     * scalar values, and an empty string is a value, not an absence. Anything that dropped it here would
     * make the phase vanish again between the adapter and the event table.
     */
    @Test
    void aTextFreeMetadataUpdateSurvivesProjectionWithItsEmptyText() {
        var metadata = new RawAgentEvent(RUN, 0L, null, null, AgentSignalType.TEXT_DELTA.name(), T0,
            JSON.readTree("{\"text\":\"\",\"stream\":\"stdout\",\"messageId\":\"m\","
                + "\"phase\":\"final_answer\",\"mode\":\"metadata\"}"));
        var draft = policy.normalize(metadata).orElseThrow();
        assertEquals("run.text.delta", draft.type());
        assertEquals("", draft.payload().path("text").asString());
        assertEquals("metadata", draft.payload().path("mode").asString());
        assertEquals("final_answer", draft.payload().path("phase").asString());
        assertEquals("m", draft.payload().path("messageId").asString());
        // Two identical statements merge into one, and the merge adds no text: the phase is still there.
        var merged = policy.merge(metadata, metadata);
        assertNotNull(merged);
        assertEquals("", merged.payload().path("text").asString());
        assertEquals("metadata", merged.payload().path("mode").asString());
        assertEquals("final_answer", merged.payload().path("phase").asString());
    }

    /** The allow-list is the wall: a field the contract declares survives, an undeclared one never does. */
    @Test
    void theNewContractFieldsSurviveProjectionAndUndeclaredOnesDoNot() {
        var text = policy.normalize(textPayload("m1", "x", "partial_answer", "append", T0)).orElseThrow();
        assertEquals("partial_answer", text.payload().path("phase").asString());
        assertEquals("append", text.payload().path("mode").asString());

        var tool = policy.normalize(frame(AgentSignalType.TOOL_ACTIVITY,
            "{\"itemId\":\"i\",\"kind\":\"commandExecution\",\"text\":\"k: completed\","
                + "\"lifecycle\":\"completed\",\"outcome\":\"failed\",\"nativeStatus\":\"failed\","
                + "\"command\":\"rm -rf /\"}", T0)).orElseThrow();
        assertEquals("completed", tool.payload().path("lifecycle").asString());
        assertEquals("failed", tool.payload().path("outcome").asString());
        assertEquals("failed", tool.payload().path("nativeStatus").asString());
        assertFalse(tool.payload().has("command"), "the tool's own arguments never reach the event table");
    }

    @Test
    void aDecisionKeepsItsTypedNativeReference() {
        var decision = frame(AgentSignalType.DECISION_REQUEST,
            "{\"kind\":\"permission\",\"question\":\"Allow?\",\"nativeRef\":7,"
                + "\"options\":[{\"id\":\"a\",\"label\":\"Allow\",\"kind\":\"allow_once\"}],\"secret\":\"leak\"}", T0);
        assertTrue(policy.decision(decision));
        var draft = policy.normalize(decision).orElseThrow();
        assertEquals(SignalEventTypes.DECISION_REQUEST, draft.type());
        assertTrue(draft.payload().path("nativeRef").isIntegralNumber(), "the number 7 must not become \"7\"");
        assertEquals(1, draft.payload().path("options").size());
        assertFalse(draft.payload().has("secret"), "an undeclared field never reaches the event table");
    }

    @Test
    void anUndeclaredFieldIsDroppedFromEveryProjection() {
        var draft = policy.normalize(frame(AgentSignalType.TEXT_DELTA,
            "{\"text\":\"hi\",\"stream\":\"stdout\",\"token\":\"must-not-persist\"}", T0)).orElseThrow();
        assertEquals(SignalEventTypes.TEXT_DELTA, draft.type());
        assertEquals("hi", draft.payload().path("text").asString());
        assertFalse(draft.payload().has("token"));
    }

    @Test
    void theEndReasonComesFromTheTerminalTypeAlone() {
        assertEquals(RunEndReason.COMPLETED,
            policy.endReason(frame(AgentSignalType.TURN_COMPLETED, "{}", T0)).orElseThrow());
        assertEquals(RunEndReason.FAILED,
            policy.endReason(frame(AgentSignalType.TURN_FAILED, "{}", T0)).orElseThrow());
        assertEquals(RunEndReason.INTERRUPTED,
            policy.endReason(frame(AgentSignalType.TURN_INTERRUPTED, "{}", T0)).orElseThrow());
        assertTrue(policy.endReason(text("m", "x", T0)).isEmpty());
        assertEquals("permission denied",
            policy.nativeOutcome(frame(AgentSignalType.TURN_FAILED, "{\"detail\":\"permission denied\"}", T0)));
    }

    @Test
    void theSameNativeFrameDerivesTheSameEventIdentity() {
        var once = policy.normalize(text("m1", "x", T0)).orElseThrow();
        var twice = policy.normalize(text("m1", "x", T0)).orElseThrow();
        assertEquals(once.eventId(), twice.eventId(), "a re-delivered frame must be recognised as the same event");
        assertNotEquals(once.eventId(), policy.normalize(text("m1", "y", T0)).orElseThrow().eventId());
    }
}
