package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FaultControllerTest {

    private static FaultController controller() {
        return new FaultController(new MutableClock(Instant.parse("2026-11-07T00:00:00Z")),
            Duration.ofSeconds(2));
    }

    @Test
    void pauseBlocksUntilReleasedAndRecordsBothEdges() throws Exception {
        FaultController faults = controller();
        faults.arm(FaultPoint.T1_AFTER_COMMIT, FaultController.Action.PAUSE, 0, "drop response");
        AtomicReference<String> outcome = new AtomicReference<>();
        Thread worker = Thread.ofPlatform().start(() -> {
            faults.hit(FaultPoint.T1_AFTER_COMMIT);
            outcome.set("resumed");
        });

        assertTrue(faults.awaitHit(FaultPoint.T1_AFTER_COMMIT, 1, Duration.ofSeconds(1)));
        assertEquals(null, outcome.get(), "the worker must still be blocked");
        assertTrue(faults.release(FaultPoint.T1_AFTER_COMMIT));
        worker.join(2_000);
        assertEquals("resumed", outcome.get());
        assertFalse(faults.hasPendingPause());
        assertTrue(faults.events(FaultPoint.T1_AFTER_COMMIT).stream()
            .anyMatch(event -> event.phase().equals("PAUSED")));
        assertTrue(faults.events(FaultPoint.T1_AFTER_COMMIT).stream()
            .anyMatch(event -> event.phase().equals("RELEASED")));
    }

    @Test
    void throwPreservesTheExactBoundary() {
        FaultController faults = controller();
        faults.arm(FaultPoint.T4_AFTER_NATIVE_WRITE_BEFORE_EVIDENCE,
            FaultController.Action.THROW, 0, "journal unavailable");
        FaultController.InjectedFault fault = assertThrows(FaultController.InjectedFault.class,
            () -> faults.hit(FaultPoint.T4_AFTER_NATIVE_WRITE_BEFORE_EVIDENCE));
        assertEquals(FaultPoint.T4_AFTER_NATIVE_WRITE_BEFORE_EVIDENCE, fault.point());
        assertEquals(1, faults.hits(FaultPoint.T4_AFTER_NATIVE_WRITE_BEFORE_EVIDENCE));
    }

    @Test
    void dropIsReturnedOnlyAtTheSupportedTerminalSeam() {
        FaultController faults = controller();
        faults.arm(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH, FaultController.Action.DROP);
        FaultController.Decision decision = faults.hit(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH);
        assertEquals(FaultController.Action.DROP, decision.action());
        assertFalse(faults.hasPendingPause());
        assertTrue(FaultPoint.DRIVER_TERMINAL_BEFORE_PUBLISH.supportsDrop());
    }

    @ParameterizedTest
    @EnumSource(value = FaultPoint.class, names = "DRIVER_TERMINAL_BEFORE_PUBLISH", mode = EnumSource.Mode.EXCLUDE)
    void dropIsRejectedAtEveryUnsupportedSeam(FaultPoint point) {
        FaultController faults = controller();
        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
            () -> faults.arm(point, FaultController.Action.DROP));
        assertTrue(refusal.getMessage().contains(point.name()));
        assertFalse(point.supportsDrop());
        assertTrue(faults.events().isEmpty(), "rejected arm must not record or consume a seam");
    }

    @Test
    void skipLeavesEarlierHitsPassing() throws Exception {
        FaultController faults = controller();
        faults.arm(FaultPoint.CLAIM_BEFORE_ENTER, FaultController.Action.PAUSE, 1, "second hit pauses");
        assertEquals(FaultController.Action.PASS,
            faults.hit(FaultPoint.CLAIM_BEFORE_ENTER).action());
        AtomicReference<String> outcome = new AtomicReference<>();
        Thread worker = Thread.ofPlatform().start(() -> {
            faults.hit(FaultPoint.CLAIM_BEFORE_ENTER);
            outcome.set("resumed");
        });
        assertTrue(faults.awaitHit(FaultPoint.CLAIM_BEFORE_ENTER, 1, Duration.ofSeconds(1)));
        assertEquals(null, outcome.get());
        faults.release(FaultPoint.CLAIM_BEFORE_ENTER);
        worker.join(2_000);
        assertEquals("resumed", outcome.get());
    }

    @Test
    void pauseTimeoutFailsClosed() {
        FaultController faults = new FaultController(
            new MutableClock(Instant.parse("2026-11-07T00:00:00Z")), Duration.ofMillis(30));
        faults.arm(FaultPoint.STOP_BEFORE_REQUEST, FaultController.Action.PAUSE);
        assertThrows(IllegalStateException.class,
            () -> faults.hit(FaultPoint.STOP_BEFORE_REQUEST));
        assertFalse(faults.hasPendingPause());
    }

    @Test
    void eventsCarryIncreasingSequenceNumbers() {
        FaultController faults = controller();
        faults.hit(FaultPoint.T1_BEFORE_COMMIT);
        faults.hit(FaultPoint.T1_AFTER_COMMIT);
        var events = faults.events();
        assertEquals(2, events.size());
        assertTrue(events.get(0).sequence() < events.get(1).sequence());
    }
}
