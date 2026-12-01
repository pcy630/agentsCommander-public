package dev.agentsmaster.runner.exec;

import dev.agentsmaster.adapter_api.AgentSignalType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The one-to-one alignment between the eight normalized signal types and the eight persisted run event
 * types (design §8.1). A ninth of either without the other is a build failure, not a runtime surprise:
 * an unmapped signal would be silently dropped and an unmapped event type could never be written.
 */
class SignalEventTypesTest {

    @Test
    void everySignalTypeHasExactlyOneEventTypeAndNoEventTypeIsUnreachable() {
        Set<String> fromSignals = new HashSet<>();
        for (AgentSignalType type : AgentSignalType.values()) {
            String eventType = SignalEventTypes.eventType(type);
            assertTrue(fromSignals.add(eventType), "two signals share an event type: " + eventType);
            assertFalse(SignalEventTypes.fields(eventType).isEmpty(), "no allow-list for " + eventType);
        }
        assertEquals(AgentSignalType.values().length, fromSignals.size());
        assertEquals(fromSignals, SignalEventTypes.allEventTypes());
    }

    @Test
    void everyDeclaredEventTypeBelongsToASignal() {
        Set<String> declared = Arrays.stream(AgentSignalType.values())
            .map(SignalEventTypes::eventType).collect(java.util.stream.Collectors.toSet());
        for (String eventType : SignalEventTypes.allEventTypes())
            assertTrue(declared.contains(eventType), "event type without a signal: " + eventType);
    }

    @Test
    void anUnknownEventTypeIsRejectedRatherThanGivenAnEmptyAllowList() {
        assertThrows(IllegalArgumentException.class, () -> SignalEventTypes.fields("task.state"));
        assertEquals(Set.of("kind", "question", "options", "questions", "nativeRef"),
            SignalEventTypes.fields(SignalEventTypes.DECISION_REQUEST));
    }

    @Test
    void theReplyProjectionReadsTheSameTextDeltaTypeThePipelineWrites() {
        assertEquals(SignalEventTypes.TEXT_DELTA, dev.agentsmaster.persistence.RunEventRepository.TEXT_DELTA,
            "two spellings of one type would project an empty reply for every turn");
    }
}
