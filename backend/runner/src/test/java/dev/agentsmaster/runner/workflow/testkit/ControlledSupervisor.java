package dev.agentsmaster.runner.workflow.testkit;

import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchEntry;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test-only OS-supervisor double.
 *
 * <p>It records whether a launch was accepted, refused before spawn, or failed after a possible spawn,
 * and it returns an explicit {@link StopOutcome}. That distinction is the point: a supervisor failure is
 * never a stop proof, and {@code present()} may be TRUE, FALSE or EMPTY. A test that wants "stopped but
 * unconfirmed" gets exactly that, not a fabricated success.
 *
 * <p>It is not a process controller and must not be used as E3 evidence. Real stop proof still comes
 * from {@code LocalProcessSupervisor}/{@code SystemdProcessSupervisor} and the OS.
 */
public final class ControlledSupervisor implements ProcessSupervisor {

    /** What launch() does. THROW_AFTER_POSSIBLE_SPAWN is deliberately not a LaunchRefusedException. */
    public enum LaunchBehavior { ACCEPT, REFUSE_EXECUTABLE_MISSING, THROW_AFTER_POSSIBLE_SPAWN }

    /** What stop() returns. A confirmed outcome is the only one that permits slot release. */
    public enum StopBehavior {
        CONFIRMED_ALREADY_EXITED,
        CONFIRMED_TERMINATE,
        UNCONFIRMED_TREE_ALIVE,
        UNCONFIRMED_UNREADABLE,
        THROW
    }

    private final FaultController faults;
    private final MutableClock clock;
    private final Map<String, LaunchSpec> specs = new ConcurrentHashMap<>();
    private final Map<String, RunHandle> handles = new ConcurrentHashMap<>();
    private final Set<String> launched = ConcurrentHashMap.newKeySet();
    private final Set<String> confirmedStopped = ConcurrentHashMap.newKeySet();
    private final List<String> launches = new CopyOnWriteArrayList<>();
    private final List<String> stops = new CopyOnWriteArrayList<>();
    private final List<String> releases = new CopyOnWriteArrayList<>();
    private final AtomicInteger releaseCount = new AtomicInteger();

    private volatile LaunchBehavior launchBehavior = LaunchBehavior.ACCEPT;
    private volatile StopBehavior stopBehavior = StopBehavior.CONFIRMED_ALREADY_EXITED;
    private volatile Boolean presentOverride;
    private volatile EndFacts endFacts = EndFacts.unknown();

    public ControlledSupervisor(FaultController faults, MutableClock clock) {
        this.faults = Objects.requireNonNull(faults, "faults");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override public RunHandle launch(String runId, LaunchSpec spec) {
        launches.add(runId);
        specs.put(runId, spec);
        faults.hit(FaultPoint.SUPERVISOR_LAUNCH_ENTERED);
        switch (launchBehavior) {
            case REFUSE_EXECUTABLE_MISSING -> throw new LaunchRefusedException(
                LaunchRefusedException.Reason.EXECUTABLE_MISSING,
                "controlled fixture refuses before spawn: " + spec.executable());
            case THROW_AFTER_POSSIBLE_SPAWN -> throw new IllegalStateException(
                "controlled fixture failed after a possible spawn; no stop proof exists");
            case ACCEPT -> { }
        }
        var handle = new RunHandle(runId, ProcessSupervisor.unitName(runId), clock.instant(), 4_242L);
        handles.put(runId, handle);
        launched.add(runId);
        faults.hit(FaultPoint.SUPERVISOR_LAUNCH_ACCEPTED);
        return handle;
    }

    @Override public StopOutcome stop(String runId) {
        stops.add(runId);
        faults.hit(FaultPoint.SUPERVISOR_STOP_ENTERED);
        StopOutcome outcome = switch (stopBehavior) {
            case CONFIRMED_ALREADY_EXITED -> StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);
            case CONFIRMED_TERMINATE -> StopOutcome.stopped(StopOutcome.Method.TERMINATE);
            case UNCONFIRMED_TREE_ALIVE ->
                StopOutcome.unconfirmed("controlled tree still has a live member");
            case UNCONFIRMED_UNREADABLE ->
                StopOutcome.unconfirmed("controlled host cannot enumerate the process tree");
            case THROW -> throw new IllegalStateException("controlled supervisor stop failed");
        };
        if (outcome instanceof StopOutcome.Stopped) {
            launched.remove(runId);
            confirmedStopped.add(runId);
        }
        faults.hit(FaultPoint.SUPERVISOR_STOP_RETURNED);
        return outcome;
    }

    @Override public EndFacts endFacts(String runId) { return endFacts; }

    @Override public Optional<Boolean> present(String runId) {
        Boolean override = presentOverride;
        if (override != null) return Optional.of(override);
        if (launched.contains(runId)) return Optional.of(true);
        if (confirmedStopped.contains(runId)) return Optional.of(false);
        return Optional.empty();
    }

    @Override public void release(String runId) {
        faults.hit(FaultPoint.SUPERVISOR_RELEASE);
        releases.add(runId);
        releaseCount.incrementAndGet();
        launched.remove(runId);
        confirmedStopped.remove(runId);
        handles.remove(runId);
    }

    @Override public Optional<LaunchEntry> startedEntry(String runId) {
        return Optional.empty();
    }

    @Override public RuntimeIo io(String runId) {
        return new RuntimeIo() {
            private final OutputStream stdin = new ByteArrayOutputStream();
            private final InputStream stdout = new ByteArrayInputStream(new byte[0]);
            private final InputStream stderr = new ByteArrayInputStream(new byte[0]);

            @Override public OutputStream stdin() { return stdin; }
            @Override public InputStream stdout() { return stdout; }
            @Override public InputStream stderr() { return stderr; }
            @Override public boolean outputUntruncated() { return true; }
        };
    }

    public ControlledSupervisor launchBehavior(LaunchBehavior behavior) {
        this.launchBehavior = Objects.requireNonNull(behavior, "behavior");
        return this;
    }

    public ControlledSupervisor stopBehavior(StopBehavior behavior) {
        this.stopBehavior = Objects.requireNonNull(behavior, "behavior");
        return this;
    }

    /** Forces present() to a chosen three-state answer; null restores the recorded default. */
    public ControlledSupervisor presentOverride(Boolean present) {
        this.presentOverride = present;
        return this;
    }

    public ControlledSupervisor endFacts(EndFacts facts) {
        this.endFacts = Objects.requireNonNull(facts, "facts");
        return this;
    }

    public List<String> launches() { return List.copyOf(launches); }
    public List<String> stops() { return List.copyOf(stops); }
    public List<String> releases() { return List.copyOf(releases); }
    public Optional<LaunchSpec> spec(String runId) { return Optional.ofNullable(specs.get(runId)); }
    public int releaseCount() { return releaseCount.get(); }
}
