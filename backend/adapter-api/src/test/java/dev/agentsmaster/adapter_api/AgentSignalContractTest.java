package dev.agentsmaster.adapter_api;

import dev.agentsmaster.domain.RunEndReason;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * T0.3 pins the new semantic contracts before any call site exists. The assertions protect the two
 * properties later cards depend on: the vocabulary is closed and mirrored (signal types, end reasons)
 * and a native reference keeps its JSON type, so numeric {@code 0} can never be mistaken for {@code "0"}.
 */
class AgentSignalContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A minimal driver-side normalizer: exactly the shape a Provider will implement in T1.7. */
    private static final Normalizer DECISION_FIXTURE = frame -> {
        var reference = frame.path("requestId");
        if (reference.isMissingNode() || reference.isNull()) return Normalizer.dropped("missing_request_id", false);
        var payload = JSON.createObjectNode();
        payload.set("requestId", reference.deepCopy());
        return Normalizer.mapped(new AgentSignal(AgentSignalType.DECISION_REQUEST, SignalOwner.DRIVER, Instant.EPOCH, payload));
    };

    @Test void theSignalVocabularyIsTheEightContractValues() {
        assertEquals(List.of("TURN_STARTED","TEXT_DELTA","TOOL_ACTIVITY","DECISION_REQUEST","TURN_COMPLETED","TURN_FAILED","TURN_INTERRUPTED","PROGRESS"),
            Arrays.stream(AgentSignalType.values()).map(Enum::name).toList());
        assertTrue(Arrays.stream(AgentSignalType.values()).noneMatch(type -> type.name().contains("GAP")),
            "an output gap is a completeness fact, never an agent signal");
    }

    @Test void theAdapterEndVocabularyMirrorsThePersistedOne() {
        assertEquals(9, EndReason.values().length);
        assertEquals(Arrays.stream(RunEndReason.values()).map(Enum::name).toList(),
            Arrays.stream(EndReason.values()).map(Enum::name).toList());
        for (var reason : EndReason.values()) assertEquals(reason, EndReason.of(reason.persisted()));
        assertEquals(RunEndReason.OUTPUT_LOST, EndReason.OUTPUT_LOST.persisted());
    }

    @Test void aNumericZeroReferenceIsNotTheStringZero() {
        var numeric = (Mapped) DECISION_FIXTURE.take(JSON.readTree("{\"requestId\":0}"));
        var textual = (Mapped) DECISION_FIXTURE.take(JSON.readTree("{\"requestId\":\"0\"}"));
        var number = numeric.signal().payload().get("requestId");
        var string = textual.signal().payload().get("requestId");
        assertTrue(number.isNumber()); assertFalse(number.isString());
        assertTrue(string.isString()); assertFalse(string.isNumber());
        // Both coerce to the same int, which is exactly why identity must come from the JSON type.
        assertEquals(0, number.asInt()); assertEquals(0, string.asInt());
        assertNotEquals(number, string);
        assertNotEquals(numeric.signal().payload(), textual.signal().payload());
    }

    @Test void anUnknownVendorFrameIsAnExplicitDropAndNotAnOutputGap() {
        var dropped = DECISION_FIXTURE.take(JSON.readTree("{\"vendorExtension\":true}"));
        assertInstanceOf(Dropped.class, dropped);
        var reason = ((Dropped) dropped).reason();
        assertEquals("missing_request_id", reason);
        assertFalse(((Dropped) dropped).vendorUnknown(), "a understood-but-ignored frame is not a vendor-unknown frame");
        assertTrue(new Dropped("unknown_notification", true).vendorUnknown());
        assertThrows(IllegalArgumentException.class, () -> new Dropped(" ", true));
        assertThrows(NullPointerException.class, () -> new Dropped(null, true));
    }

    @Test void aSignalPayloadMustBeABoundedJsonObject() {
        var payload = JSON.createObjectNode().put("text", "hello");
        assertThrows(IllegalArgumentException.class, () -> new AgentSignal(AgentSignalType.TEXT_DELTA, SignalOwner.DRIVER, Instant.EPOCH, JSON.createArrayNode()));
        assertThrows(IllegalArgumentException.class, () -> new AgentSignal(AgentSignalType.TEXT_DELTA, SignalOwner.DRIVER, Instant.EPOCH,
            JSON.createObjectNode().put("text", "x".repeat(AgentSignal.MAX_PAYLOAD_BYTES))));
        assertThrows(NullPointerException.class, () -> new AgentSignal(null, SignalOwner.DRIVER, Instant.EPOCH, payload));
        assertThrows(NullPointerException.class, () -> new AgentSignal(AgentSignalType.TEXT_DELTA, null, Instant.EPOCH, payload));
        assertEquals(SignalOwner.DRIVER, new AgentSignal(AgentSignalType.TEXT_DELTA, SignalOwner.DRIVER, Instant.EPOCH, payload).owner());
    }
}
