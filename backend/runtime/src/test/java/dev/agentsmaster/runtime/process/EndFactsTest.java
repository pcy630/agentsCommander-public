package dev.agentsmaster.runtime.process;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.EofState;

/** The fact record and the stop verdict are pure values, so they are asserted without any process. */
class EndFactsTest {

    @Test void unknownFactsAreNullAndNeverZero() {
        var facts = EndFacts.unknown();
        assertNull(facts.exitCode());
        assertNull(facts.signal());
        assertNull(facts.eof());
        assertNull(facts.stderrTail());
        assertNull(facts.startedAt());
        assertNull(facts.endedAt());
        assertNotEquals(Integer.valueOf(0), facts.exitCode(), "0 is a real success and must not mean unknown");
    }

    @Test void keepsACleanEofFactAsAnIndependentScalar() {
        var facts = new EndFacts(0, null, EofState.CLEAN, "tail", Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
        assertEquals(Integer.valueOf(0), facts.exitCode());
        assertEquals(EofState.CLEAN, facts.eof());
        assertNull(new EndFacts(0, null, null, null, null, null).eof(), "unobserved is not unknown either");
    }

    @Test void rejectsAnUnboundedStderrTail() {
        assertThrows(IllegalArgumentException.class,
            () -> new EndFacts(1, null, null, "x".repeat(EndFacts.STDERR_TAIL_LIMIT + 1), null, null));
        assertDoesNotThrow(
            () -> new EndFacts(1, null, null, "x".repeat(EndFacts.STDERR_TAIL_LIMIT), null, null));
    }

    @Test void stoppedCarriesAConfirmationTimeAndMethod() {
        var stopped = assertInstanceOf(StopOutcome.Stopped.class,
            StopOutcome.stopped(StopOutcome.Method.FORCE_KILL));
        assertEquals(StopOutcome.Method.FORCE_KILL, stopped.method());
        assertNotNull(stopped.at());
    }

    @Test void unconfirmedRequiresAReasonAndIsNotStopped() {
        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class,
            StopOutcome.unconfirmed("ActiveState=activating"));
        assertEquals("ActiveState=activating", unconfirmed.reason());
        assertThrows(IllegalArgumentException.class, () -> StopOutcome.unconfirmed(" "));
        assertThrows(IllegalArgumentException.class, () -> StopOutcome.unconfirmed(null));
        assertFalse((Object) unconfirmed instanceof StopOutcome.Stopped, "unconfirmed must never pass a Stopped check");
    }
}
