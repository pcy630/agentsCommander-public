package dev.agentsmaster.runner.workflow.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ControlledSupervisorTest {

    @TempDir Path directory;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-07T00:00:00Z"));
    private final FaultController faults = new FaultController(clock, Duration.ofSeconds(2));

    private LaunchSpec spec() {
        return new LaunchSpec("controlled-cli", List.of("--controlled"), directory, Map.of(),
            Duration.ofSeconds(2));
    }

    @Test
    void unconfirmedStopKeepsPresentAndDoesNotRelease() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.launch("run-1", spec());
        supervisor.stopBehavior(ControlledSupervisor.StopBehavior.UNCONFIRMED_TREE_ALIVE);

        StopOutcome outcome = supervisor.stop("run-1");

        assertInstanceOf(StopOutcome.Unconfirmed.class, outcome);
        assertTrue(supervisor.present("run-1").orElseThrow());
        assertEquals(0, supervisor.releaseCount());
    }

    @Test
    void confirmedStopAllowsExplicitRelease() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.launch("run-1", spec());
        supervisor.stopBehavior(ControlledSupervisor.StopBehavior.CONFIRMED_TERMINATE);

        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("run-1"));
        assertFalse(supervisor.present("run-1").orElseThrow());
        assertEquals(0, supervisor.releaseCount());

        supervisor.release("run-1");
        assertEquals(1, supervisor.releaseCount());
        assertEquals(List.of("run-1"), supervisor.releases());
    }

    @Test
    void preSpawnRefusalKeepsTheRefusalProof() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.launchBehavior(ControlledSupervisor.LaunchBehavior.REFUSE_EXECUTABLE_MISSING);

        LaunchRefusedException refusal = assertThrows(LaunchRefusedException.class,
            () -> supervisor.launch("run-2", spec()));
        assertEquals(LaunchRefusedException.Reason.EXECUTABLE_MISSING, refusal.reason());
        assertEquals(0, supervisor.stops().size());
    }

    @Test
    void possibleSpawnFailureIsNotMislabeledAsRefusal() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.launchBehavior(ControlledSupervisor.LaunchBehavior.THROW_AFTER_POSSIBLE_SPAWN);

        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> supervisor.launch("run-3", spec()));
        assertFalse(failure instanceof LaunchRefusedException);
    }

    @Test
    void presentCanRepresentUnknownInsteadOfFalse() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.presentOverride(null);
        assertTrue(supervisor.present("never-seen").isEmpty());

        supervisor.presentOverride(Boolean.TRUE);
        assertTrue(supervisor.present("never-seen").orElseThrow());
        supervisor.presentOverride(Boolean.FALSE);
        assertFalse(supervisor.present("never-seen").orElseThrow());
    }

    @Test
    void launchRecordsTheExactSpecAndEndFactsStayUnknownUntilObserved() {
        ControlledSupervisor supervisor = new ControlledSupervisor(faults, clock);
        supervisor.launch("run-4", spec());

        assertEquals(List.of("run-4"), supervisor.launches());
        assertEquals(directory, supervisor.spec("run-4").orElseThrow().workingDirectory());
        assertEquals(null, supervisor.endFacts("run-4").exitCode(),
            "a missing exit code stays null, not zero");
        EndFacts observed = new EndFacts(0, null, null, null, clock.instant(), clock.instant());
        supervisor.endFacts(observed);
        assertEquals(0, supervisor.endFacts("run-4").exitCode());
    }
}
