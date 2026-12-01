package dev.agentsmaster.runtime.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.EofState;

/**
 * Asserts the exact systemd argv, the launcher-exit-is-not-a-verdict rule, the pipes handed to the
 * protocol layer, and the one judgement that decides whether a run owns its slot: unit state <em>and</em>
 * the recursive contents of its cgroup.
 *
 * <p>The launcher is the one part that cannot be faked by a return value: {@code systemd-run --pipe}
 * blocks for the unit's whole life, so a supervisor that waited for it would block the caller and leave
 * nobody draining stdout. A real local process stands in for it here, which is the only way to assert
 * "launch returned while the launcher is still running".
 *
 * <p>The cgroup is a filesystem fact, so it is injected: every test points the reader at a temporary
 * directory, which is what lets an inactive-but-populated unit be reproduced on a Windows machine with no
 * systemd at all.
 */
class SystemdProcessSupervisorTest {
    private static final Path CWD = Path.of("").toAbsolutePath();
    private static final boolean WINDOWS = System.getProperty("os.name", "")
        .toLowerCase(Locale.ROOT).startsWith("windows");
    private final FakeLauncher launcher = new FakeLauncher();
    /** Stands in for {@code /sys/fs/cgroup}: the fake {@code unit.scope} tree lives here. */
    @TempDir Path cgroupRoot;

    @AfterEach void killFixtures() { launcher.killAll(); }

    private static LaunchSpec spec(Duration stopTimeout) {
        return new LaunchSpec("/usr/local/bin/agent", List.of("--serve", "a b"), CWD,
            Map.of("B", "2", "A", "1"), stopTimeout);
    }

    private SystemdProcessSupervisor supervisor(SystemdProcessSupervisor.CommandRunner commands) {
        return supervisor(commands, Duration.ofMillis(200));
    }

    /** Every fabricated unit reports {@code ControlGroup=/unit.scope}; this reader resolves it under the temp root. */
    private SystemdProcessSupervisor supervisor(SystemdProcessSupervisor.CommandRunner commands, Duration budget) {
        return new SystemdProcessSupervisor(commands, launcher, "mc-web.service", budget,
            new CgroupGroupReader(cgroupRoot));
    }

    /** Creates one cgroup directory with the given pids in its {@code cgroup.procs}. */
    private void cgroup(String relative, String... pids) throws IOException {
        Path directory = Files.createDirectories(cgroupRoot.resolve(relative));
        Files.writeString(directory.resolve("cgroup.procs"), String.join("\n", pids));
    }

    @Test void assembleMatchesTheRequiredUnitProperties() {
        assertEquals(List.of(
            "systemd-run", "--user", "--pipe", "--unit=agentsmaster-run-r-1",
            "-p", "Type=exec",
            "-p", "Restart=no",
            "-p", "KillMode=control-group",
            "-p", "BindsTo=mc-web.service",
            "-p", "WorkingDirectory=" + CWD,
            "--setenv=A=1",
            "--setenv=B=2",
            "--", "/usr/local/bin/agent", "--serve", "a b"),
            SystemdProcessSupervisor.assemble("r-1", spec(Duration.ofSeconds(2))));
    }

    @Test void assembleKeepsAnArgumentWithSpacesAsOneElement() {
        var argv = SystemdProcessSupervisor.assemble("r-2", spec(Duration.ofSeconds(2)));
        assertEquals("a b", argv.get(argv.size() - 1), "argv is never joined into a shell string");
        assertEquals(1, argv.stream().filter("a b"::equals).count());
    }

    @Test void launchReturnsWhileTheLauncherIsStillRunning() {
        var supervisor = supervisor(systemctlAnswering("inactive", 0, "exited"));
        long started = System.nanoTime();

        var handle = supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertEquals("agentsmaster-run-r-1", handle.unitName());
        assertEquals("r-1", handle.runId());
        assertNull(handle.pid(), "systemd owns the process, so this JVM has no pid to report");
        assertTrue(elapsedMillis < 2_000, "launch blocked for " + elapsedMillis + " ms on the launcher");
        assertEquals(SystemdProcessSupervisor.assemble("r-1", spec(Duration.ofMillis(100))),
            launcher.calls().getFirst());
        assertTrue(launcher.lastAlive(), "the launcher must still be alive; a launch is not a verdict");
    }

    @Test void theLauncherPipesAreTheRunPipes() {
        var supervisor = supervisor(systemctlAnswering("inactive", 0, "exited"));
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        var io = supervisor.io("r-1");

        assertNotNull(io.stdin());
        assertNotNull(io.stdout());
        assertNotNull(io.stderr());
        assertTrue(io.outputUntruncated(), "--pipe forwards stdout directly, so this side can certify it");
    }

    @Test void theBindingTargetIsInjectableAndBlankOmitsTheProperty() {
        // Verified on the server: a user unit that says BindsTo=<a system unit> is refused outright
        // ("Unit mc-web.service not found"), so before T4.2 turns the console into a user unit the only
        // working configuration is no binding at all.
        assertEquals(List.of(
            "systemd-run", "--user", "--pipe", "--unit=agentsmaster-run-r-3",
            "-p", "Type=exec", "-p", "Restart=no", "-p", "KillMode=control-group",
            "-p", "WorkingDirectory=" + CWD,
            "--setenv=A=1", "--setenv=B=2",
            "--", "/usr/local/bin/agent", "--serve", "a b"),
            SystemdProcessSupervisor.assemble("r-3", spec(Duration.ofSeconds(2)), "  "));
        assertTrue(SystemdProcessSupervisor.assemble("r-3", spec(Duration.ofSeconds(2)), "mc-web-stage.service")
            .contains("BindsTo=mc-web-stage.service"));
    }

    /**
     * A unit left behind by a previous JVM: this supervisor never launched it, so its own map knows
     * nothing about it. The persisted unit name is the whole address, and systemd is the presence fact.
     */
    @Test void freshSupervisorStopsPreviouslyCreatedUnit() {
        var unit = new FakeUnit().state("active");
        var supervisor = supervisor(unit, Duration.ofMillis(500));

        var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("left-behind"));

        assertEquals(StopOutcome.Method.SYSTEMD_STOP, stopped.method());
        assertEquals(List.of("systemctl", "--user", "stop", "--no-block", "agentsmaster-run-left-behind"),
            unit.stopArgv(),
            "the deterministic unit name is the address, not a handle this JVM remembers; the job is queued "
                + "without blocking so the caller's budget stays in this JVM");
        assertTrue(unit.showedUnit("agentsmaster-run-left-behind"),
            "the stop is only reported after the unit itself was re-read");
        assertTrue(launcher.calls().isEmpty(), "a foreign unit has no launcher in this JVM");
        assertThrows(IllegalArgumentException.class, () -> supervisor.io("left-behind"),
            "pipes are never fabricated for a unit this JVM did not launch");
    }

    /** A failed query proves nothing, neither presence nor absence. */
    @Test void failedStateQueryDoesNotProveAbsence() {
        var unit = new FakeUnit().state("active").queriesFail();
        var supervisor = supervisor(unit, Duration.ofMillis(100));

        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("left-behind"));

        assertTrue(unit.verbCalled("kill"), "an unproven state still escalates once inside the budget");
        assertTrue(unconfirmed.reason().contains("agentsmaster-run-left-behind"), unconfirmed.reason());
    }

    /** systemd's structured "this unit does not exist" is an absence, and needs no kill. */
    @Test void confirmedMissingUnitIsAbsent() {
        var unit = new FakeUnit().missing();
        var supervisor = supervisor(unit, Duration.ofMillis(100));

        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("never-launched"));
        assertTrue(unit.verbCalled("stop"));
        assertFalse(unit.verbCalled("kill"), "a unit that was never there has nothing to kill");
    }

    /** Exit code 0 of `systemctl stop` is not a stop proof: only the unit's own state releases a run. */
    @Test void stopExitZeroAloneIsNotAStopProof() {
        var unit = new FakeUnit().state("active").stateNeverSettles();
        var supervisor = supervisor(unit, Duration.ofMillis(100));

        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("still-running"));

        assertTrue(unconfirmed.reason().contains("active"), unconfirmed.reason());
        assertTrue(unit.verbCalled("kill"), "the bounded budget escalates before giving up");
    }

    /**
     * The ordinary shape of a group that ignores SIGTERM: {@code systemctl stop} does not return until
     * systemd's own TimeoutStopSec, which is longer than the command budget. A stop that cannot finish
     * inside the budget is a reason to escalate to SIGKILL, never a reason to throw out of {@code stop}
     * and leave the group alive with no verdict recorded.
     */
    @Test void stopCommandThatOutlivesTheBudgetStillEscalates() throws IOException {
        cgroup("unit.scope");
        var unit = new FakeUnit().state("active").stopTimesOutOnce();
        var supervisor = supervisor(unit, Duration.ofMillis(100));

        var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("ignores-term"));

        assertEquals(StopOutcome.Method.SYSTEMD_STOP, stopped.method());
        assertTrue(unit.verbCalled("kill"), "a stop that never returned is escalated, not reported as a crash");
    }

    @Test void stopIsConfirmedWhenTheUnitIsInactive() {
        var commands = systemctlAnswering("inactive", 0, "exited");
        var supervisor = supervisor(commands);
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("r-1"));

        assertEquals(StopOutcome.Method.SYSTEMD_STOP, stopped.method());
        assertTrue(commands.verbCalled("stop"));
        assertFalse(commands.verbCalled("kill"), "no escalation when the unit already settled");
    }

    @Test void releaseForgetsTheRunOnceTheStopWasConfirmed() {
        var supervisor = supervisor(systemctlAnswering("inactive", 0, "exited"));
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("r-1"));

        supervisor.release("r-1");

        assertThrows(IllegalArgumentException.class, () -> supervisor.io("r-1"), "the pipes went with the record");
        assertNull(supervisor.endFacts("r-1").startedAt(), "no record means no facts to derive");
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("r-1"),
            "without a record the unit name still addresses the unit, and it reads inactive");
    }

    @Test void stopStaysUnconfirmedWhileTheUnitIsStillActivating() {
        var commands = systemctlAnswering("activating", 0, null);
        var supervisor = supervisor(commands);
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("r-1"));

        assertTrue(unconfirmed.reason().contains("activating"), unconfirmed.reason());
        assertTrue(commands.verbCalled("kill"), "the bounded timeout must escalate to SIGKILL first");
        assertTrue(commands.signalKillEscalated(), "escalation uses systemctl --user kill --signal=SIGKILL");
    }

    @Test void endFactsReadsTheScalarsWithoutInventingASignal() {
        var supervisor = supervisor(systemctlAnswering("inactive", 3, "exited"));
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        var facts = supervisor.endFacts("r-1");

        assertEquals(Integer.valueOf(3), facts.exitCode());
        assertNull(facts.signal());
        assertNull(facts.eof());
        assertNull(facts.stderrTail());
        assertNotNull(facts.startedAt());
        assertNotNull(facts.endedAt());
        assertNull(supervisor.endFacts("never-submitted").exitCode(), "unknown must not read as exit code 0");
    }

    @Test void endFactsKeepsTheExitCodeUnknownWhenTheUnitWasKilledByASignal() {
        var supervisor = supervisor(systemctlAnswering("failed", 15, "killed"));
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        var facts = supervisor.endFacts("r-1");

        assertNull(facts.exitCode(), "a signal number is not an exit code");
        assertNull(facts.signal(), "naming the signal is T4.5's semantic switch");
    }

    /**
     * RT-04: {@code ActiveState=inactive} is a statement about the unit, not about the cgroup. A unit that
     * systemd has already given up on can still hold a live grandchild — a {@code BindsTo} dependency that
     * died is the ordinary way to get here — and releasing the slot then leaves that process unowned.
     */
    @Test void inactivePopulatedGroupIsNotStopped() throws Exception {
        var unit = new FakeUnit().state("inactive");
        cgroup("unit.scope");
        cgroup("unit.scope/child.scope");
        cgroup("unit.scope/child.scope/grandchild.scope", "4242");
        var supervisor = supervisor(unit);
        supervisor.launch("r-1", spec(Duration.ofMillis(100)));

        assertEquals(Optional.of(true), supervisor.present("r-1"), "the cgroup, not the unit state, is the group");
        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("r-1"));

        assertTrue(unconfirmed.reason().contains("agentsmaster-run-r-1"), unconfirmed.reason());
        assertTrue(unit.verbCalled("kill"), "a live cgroup is escalated even when the unit calls itself inactive");
        var facts = supervisor.endFacts("r-1");
        assertNull(facts.exitCode(), "a group that still has members has no exit code to report");
        assertNull(facts.endedAt(), "the run has not ended, whatever the launcher's status says");
    }

    /** A cgroup this process cannot read is not an empty one: the claim stays until the next look. */
    @Test void unreadableGroupRetainsClaim() throws Exception {
        var unit = new FakeUnit().state("inactive");
        // A directory where cgroup.procs must be: reading it fails on every platform, without needing POSIX bits.
        Files.createDirectories(cgroupRoot.resolve("unit.scope"));
        Files.createDirectory(cgroupRoot.resolve("unit.scope").resolve("cgroup.procs"));
        var supervisor = supervisor(unit);

        assertTrue(supervisor.present("left-behind").isEmpty(), "an unreadable cgroup proves nothing either way");
        var unconfirmed = assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("left-behind"));

        assertTrue(unconfirmed.reason().contains("unreadable"), unconfirmed.reason());
        assertTrue(unit.verbCalled("kill"), "the budget is spent before the doubt is recorded");
    }

    /** The only absence systemd states outright: no unit, therefore no cgroup, therefore nothing to stop. */
    @Test void missingUnitAndGroupCanBeStopped() throws Exception {
        var unit = new FakeUnit().missing();
        var supervisor = supervisor(unit);

        assertEquals(Optional.of(false), supervisor.present("never-launched"));
        var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("never-launched"));

        assertEquals(StopOutcome.Method.SYSTEMD_STOP, stopped.method());
        assertFalse(unit.verbCalled("kill"), "a group that does not exist has nothing to kill");
    }

    /** {@code failed} is a settled unit state, and a recursively empty cgroup agrees with it. */
    @Test void failedUnitWithAnEmptyNestedGroupIsStopped() throws Exception {
        var unit = new FakeUnit().state("failed");
        cgroup("unit.scope");
        cgroup("unit.scope/child.scope");
        cgroup("unit.scope/child.scope/grandchild.scope");
        var supervisor = supervisor(unit);

        assertEquals(Optional.of(false), supervisor.present("left-behind"));
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("left-behind"));
        assertFalse(unit.verbCalled("kill"), "nothing is alive, so there is nothing to escalate");
    }

    /** The cgroup path every fabricated unit reports; the supervisor resolves it under {@link #cgroupRoot}. */
    private static final String CONTROL_GROUP = "/unit.scope";

    private static FakeCommands systemctlAnswering(String activeState, int status, String mainCode) {
        var stdout = new StringBuilder("LoadState=loaded\n")
            .append("ActiveState=").append(activeState).append('\n')
            .append("ControlGroup=").append(CONTROL_GROUP).append('\n');
        if (mainCode != null) stdout.append("ExecMainCode=").append(mainCode).append('\n')
            .append("ExecMainStatus=").append(status).append('\n');
        return new FakeCommands(new SystemdProcessSupervisor.CommandResult(0, stdout.toString(), ""));
    }

    /**
     * A tiny stand-in for one user unit: {@code stop}/{@code kill} change its state, {@code show} reports
     * it. It can also model the two failures the design cares about — a unit that is not there at all and
     * a manager that cannot answer — because neither may ever be read as "stopped".
     */
    private static final class FakeUnit implements SystemdProcessSupervisor.CommandRunner {
        private final List<List<String>> calls = new CopyOnWriteArrayList<>();
        private volatile String state = "active";
        private volatile boolean missing;
        private volatile boolean queriesFail;
        private volatile boolean settleOnStop = true;
        /** How many {@code stop} calls fail the way a wedged {@code systemctl} does: a bounded timeout. */
        private final java.util.concurrent.atomic.AtomicInteger stopTimeouts =
            new java.util.concurrent.atomic.AtomicInteger();

        FakeUnit state(String value) { this.state = value; return this; }
        FakeUnit missing() { this.missing = true; this.state = "inactive"; return this; }
        FakeUnit queriesFail() { this.queriesFail = true; return this; }
        FakeUnit stateNeverSettles() { this.settleOnStop = false; return this; }
        FakeUnit stopTimesOutOnce() { this.stopTimeouts.set(1); return this; }

        @Override public SystemdProcessSupervisor.CommandResult run(List<String> argv) {
            calls.add(List.copyOf(argv));
            if (argv.contains("stop") && stopTimeouts.getAndUpdate(left -> Math.max(0, left - 1)) > 0)
                throw new IllegalStateException("systemd command timed out: systemctl");
            if (argv.contains("show")) {
                if (queriesFail) {
                    return new SystemdProcessSupervisor.CommandResult(1, "",
                        "Failed to connect to bus: No such file or directory");
                }
                if (missing) {
                    // What systemd itself prints for an unknown unit: a structured absence, exit 4.
                    return new SystemdProcessSupervisor.CommandResult(4,
                        "LoadState=not-found\nActiveState=inactive\nControlGroup=\n", "");
                }
                return new SystemdProcessSupervisor.CommandResult(0,
                    "LoadState=loaded\nActiveState=" + state + "\nControlGroup=" + CONTROL_GROUP + "\n", "");
            }
            if ((argv.contains("stop") || argv.contains("kill")) && settleOnStop) state = "inactive";
            return new SystemdProcessSupervisor.CommandResult(0, "", "");
        }

        List<String> stopArgv() {
            return calls.stream().filter(argv -> argv.contains("stop")).findFirst().orElseThrow();
        }

        boolean verbCalled(String verb) {
            return calls.stream().anyMatch(argv -> argv.contains(verb));
        }

        boolean showedUnit(String unit) {
            return calls.stream().anyMatch(argv -> argv.contains("show") && argv.contains(unit));
        }
    }

    /** Answers the short {@code systemctl} calls; a launcher is never routed through here any more. */
    private static final class FakeCommands implements SystemdProcessSupervisor.CommandRunner {
        private final List<List<String>> calls = new CopyOnWriteArrayList<>();
        private final SystemdProcessSupervisor.CommandResult answer;

        FakeCommands(SystemdProcessSupervisor.CommandResult answer) { this.answer = answer; }

        @Override public SystemdProcessSupervisor.CommandResult run(List<String> argv) {
            calls.add(List.copyOf(argv));
            return answer;
        }

        boolean verbCalled(String verb) {
            return calls.stream().anyMatch(argv -> argv.contains(verb));
        }

        boolean signalKillEscalated() {
            return calls.stream().anyMatch(argv -> argv.contains("kill") && argv.contains("--signal=SIGKILL"));
        }
    }

    /** Starts a real local process instead of {@code systemd-run}; records the argv it was handed. */
    private static final class FakeLauncher implements SystemdProcessSupervisor.Launcher {
        private final List<List<String>> calls = new CopyOnWriteArrayList<>();
        private final List<Process> started = new CopyOnWriteArrayList<>();

        @Override public Process start(List<String> argv) {
            calls.add(List.copyOf(argv));
            try {
                Process process = WINDOWS
                    ? new ProcessBuilder("cmd", "/c", "ping", "-n", "30", "127.0.0.1").start()
                    : new ProcessBuilder("sh", "-c", "sleep 30").start();
                started.add(process);
                return process;
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        List<List<String>> calls() { return calls; }

        boolean lastAlive() { return !started.isEmpty() && started.getLast().isAlive(); }

        void killAll() {
            started.forEach(Process::destroyForcibly);
            started.forEach(process -> {
                try { process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
        }
    }
}
