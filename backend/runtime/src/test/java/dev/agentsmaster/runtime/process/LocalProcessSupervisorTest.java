package dev.agentsmaster.runtime.process;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import dev.agentsmaster.adapter_api.EofState;

/**
 * Real child processes, no fakes.
 *
 * <p>The stop-timeout branch is covered elsewhere: on Windows {@code destroy()} is {@code
 * TerminateProcess}, so nothing local can ignore it, and the branch is asserted through {@link
 * StopOutcome} state machine tests plus {@link SystemdProcessSupervisorTest}'s {@code
 * ActiveState=activating} case, which is the same code path with a fake runner.
 */
class LocalProcessSupervisorTest {
    private static final boolean WINDOWS = System.getProperty("os.name", "")
        .toLowerCase(Locale.ROOT).startsWith("windows");
    private static final Path CWD = Path.of("").toAbsolutePath();
    private static final Duration STOP = Duration.ofSeconds(3);

    /** A fixture that forks a real grandchild: {@code cmd.exe -> PING.EXE}, or {@code sh -> sleep}. */
    private static LaunchSpec longRunning() {
        return WINDOWS
            ? new LaunchSpec("cmd", List.of("/c", "ping", "-n", "30", "127.0.0.1"), CWD, Map.of(), STOP)
            : new LaunchSpec("sh", List.of("-c", "sleep 30"), CWD, Map.of(), STOP);
    }

    @Test void stopTakesTheWholeTreeAndLeavesNoOrphan() throws Exception {
        var supervisor = new LocalProcessSupervisor();
        // POSIX shells may exec their last command: an explicit wait guarantees a real child.
        var spec = WINDOWS ? longRunning() : new LaunchSpec("sh", List.of("-c", "sleep 30 & wait"), CWD, Map.of(), STOP);
        var handle = supervisor.launch("t13-tree", spec);
        var owned = new ArrayList<OwnedProcess>();
        try {
            var parent = remember(owned, ProcessHandle.of(handle.pid()).orElseThrow(), "tree-parent");
            assertEquals("agentsmaster-run-t13-tree", handle.unitName());
            assertTrue(parent.handle().isAlive(), "fixture must be running before the stop");
            var worker = awaitWorker(parent.handle(), owned);
            assertTrue(worker.handle().isAlive(), "actual PING/sleep worker must be alive before stop");
            trace("pre-stop-parent", parent); trace("pre-stop-worker", worker);
            assertThrows(org.opentest4j.AssertionFailedError.class, () -> assertNoProcessWithPid(worker),
                "live worker must never be classified as absent");
            System.out.println("NEGATIVE live_worker_rejected=true pid=" + worker.pid());
            Instant begin = Instant.now(); long started = System.nanoTime();
            var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("t13-tree"));
            System.out.println("STOP begin=" + begin + " end=" + Instant.now() + " elapsed_ms="
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started) + " verdict=" + stopped.method());
            assertTrue(EnumSet.of(StopOutcome.Method.TERMINATE, StopOutcome.Method.FORCE_KILL,
                StopOutcome.Method.TASKKILL).contains(stopped.method()), "unexpected " + stopped.method());
            trace("post-stop-parent", parent); trace("post-stop-worker", worker);
            awaitDead(parent.pid()); awaitDead(worker.pid());
            assertNoProcessWithPid(parent); assertNoProcessWithPid(worker);
        } finally { cleanupOwned(owned); supervisor.release("t13-tree"); }
    }

    /**
     * RT-03: the parent is not the group. A launcher that forks a worker and exits must not let the
     * supervisor report the run as gone while the worker is still writing.
     *
     * <p>POSIX reparents an orphan to init, so its parent link is gone and a process tree cannot answer at
     * all; the platform that needs this proof is Windows, where the parent pid stays on the orphan.
     */
    @Test void parentExitsButChildStillRunsIsNotStopped() throws Exception {
        assumeTrue(WINDOWS, "POSIX reparents orphans; the process-tree proof only exists on Windows");
        var supervisor = new LocalProcessSupervisor();
        var childArgv = List.of("cmd", "/c", "ping", "-n", "60", "127.0.0.1");
        var parentArgv = new ArrayList<String>(List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"), ParentThatExits.class.getName()));
        parentArgv.addAll(childArgv);
        var spec = new LaunchSpec(parentArgv.getFirst(), parentArgv.subList(1, parentArgv.size()), CWD, Map.of(), STOP);
        var handle = supervisor.launch("t13-orphan", spec);
        var owned = new ArrayList<OwnedProcess>();
        try {
            var parent = remember(owned, ProcessHandle.of(handle.pid()).orElseThrow(), "orphan-parent");
            long child;
            try (var stdout = supervisor.io("t13-orphan").stdout();
                 var reader = new BufferedReader(new InputStreamReader(stdout, StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                assertNotNull(line, "the parent must report the worker pid before it exits");
                child = Long.parseLong(line.trim());
            }
            var launcher = remember(owned, ProcessHandle.of(child).orElseThrow(), "orphan-cmd");
            var worker = awaitWorker(launcher.handle(), owned);
            assertTrue(worker.handle().isAlive(), "real PING must be alive before parent exits");
            supervisor.io("t13-orphan").stdin().close(); // release the parent only after identities were captured
            awaitDead(parent.pid());
            assertTrue(alive(child), "the fixture must have left a running worker behind");
            assertEquals(java.util.Optional.of(true), supervisor.present("t13-orphan"),
                "a live descendant keeps the group present, whatever the parent did");
            Instant begin = Instant.now(); var outcome = supervisor.stop("t13-orphan");
            System.out.println("ORPHAN_STOP begin=" + begin + " end=" + Instant.now() + " verdict=" + outcome);
            assertFalse(alive(parent.pid()));
            if (outcome instanceof StopOutcome.Stopped stopped) {
                assertNotEquals(StopOutcome.Method.ALREADY_EXITED, stopped.method(),
                    "the parent's exit alone is not a stop of the group");
                assertFalse(alive(child), "a Stopped verdict must mean the whole group is gone");
                assertFalse(worker.handle().isAlive(), "a Stopped verdict must also mean the actual PING worker is gone");
            } else {
                assertInstanceOf(StopOutcome.Unconfirmed.class, outcome);
                assertTrue(alive(child), "an unconfirmed stop leaves the worker running");
            }
            trace("orphan-post-stop-cmd", launcher); trace("orphan-post-stop-worker", worker);
        } finally { cleanupOwned(owned); supervisor.release("t13-orphan"); }
    }

    @Test void stopOfAnUnknownRunIsUnconfirmedInsteadOfThrowing() {
        var outcome = assertInstanceOf(StopOutcome.Unconfirmed.class,
            new LocalProcessSupervisor().stop("never-launched"));
        assertTrue(outcome.reason().contains("never-launched"));
    }

    @Test void releaseForgetsTheRunSoALongLivedJvmDoesNotAccumulate() throws Exception {
        var supervisor = new LocalProcessSupervisor();
        var handle = supervisor.launch("t13-release", longRunning());
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("t13-release"));

        supervisor.release("t13-release");

        assertThrows(IllegalArgumentException.class, () -> supervisor.io("t13-release"), "the pipes went with it");
        assertTrue(supervisor.present("t13-release").isEmpty(), "a released run is no longer provable");
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("t13-release"));
        awaitDead(handle.pid());
    }

    @Test void endFactsReportsTheRealExitCodeAndNullWhenNoProcessWasSeen() throws Exception {
        var supervisor = new LocalProcessSupervisor();
        var spec = WINDOWS
            ? new LaunchSpec("cmd", List.of("/c", "exit", "3"), CWD, Map.of(), STOP)
            : new LaunchSpec("sh", List.of("-c", "exit 3"), CWD, Map.of(), STOP);
        var handle = supervisor.launch("t13-exit", spec);
        awaitDead(handle.pid());

        var facts = supervisor.endFacts("t13-exit");
        assertEquals(Integer.valueOf(3), facts.exitCode());
        assertNull(facts.signal(), "exitValue cannot tell exit(143) from SIGTERM");
        assertNull(facts.eof(), "a supervisor watches the process, not the protocol stream");

        var unobserved = supervisor.endFacts("never-launched");
        assertNull(unobserved.exitCode(), "no process observed must not read as exit code 0");
        assertNull(unobserved.endedAt());
    }

    @Test void refusesToSuperviseTheSameRunTwice() {
        var supervisor = new LocalProcessSupervisor();
        supervisor.launch("t13-duplicate", longRunning());
        try {
            assertThrows(IllegalStateException.class, () -> supervisor.launch("t13-duplicate", longRunning()));
        } finally {
            assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("t13-duplicate"));
        }
    }

    @Test void ioIsOnlyAvailableForASupervisedRun() {
        assertThrows(IllegalArgumentException.class, () -> new LocalProcessSupervisor().io("never-launched"));
    }

    /**
     * RT-02: a program that no PATH entry contains can never be spawned, and the caller must be told so
     * with a type it can act on instead of a generic IO failure it has to treat as "maybe spawned".
     */
    @Test void refusesABareNameThatNoPathEntryContains() {
        var supervisor = new LocalProcessSupervisor();
        var absent = new LaunchSpec("agentsmaster-absent-cli", List.of(), CWD, Map.of(), STOP);

        var refused = assertThrows(LaunchRefusedException.class,
            () -> supervisor.launch("t13-absent", absent));

        assertEquals(LaunchRefusedException.Reason.EXECUTABLE_MISSING, refused.reason());
        assertTrue(supervisor.present("t13-absent").isEmpty(), "a refused launch records no process");
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("t13-absent"));
        assertThrows(IllegalArgumentException.class, () -> supervisor.io("t13-absent"));
    }

    /** The same proof for an explicitly named file: a relative path is resolved against the working dir. */
    @Test void refusesAnExplicitPathThatDoesNotExistUnderTheWorkingDirectory() {
        var supervisor = new LocalProcessSupervisor();
        var absent = new LaunchSpec("./agentsmaster-absent-cli", List.of(), CWD, Map.of(), STOP);

        var refused = assertThrows(LaunchRefusedException.class,
            () -> supervisor.launch("t13-absent-path", absent));

        assertEquals(LaunchRefusedException.Reason.EXECUTABLE_MISSING, refused.reason());
        assertTrue(supervisor.present("t13-absent-path").isEmpty());
    }

    /**
     * Control group: resolution finding a real program must never become a refusal.
     *
     * <p>The name is bare and the search path comes from the spec's own environment, which is the lookup
     * the supervisor is required to perform. On Windows the file on disk is {@code java.EXE}, so passing
     * here also proves the PATHEXT step: nothing named {@code java} exists in that directory.
     */
    @Test void launchesABareNameResolvedThroughTheSpecifiedPath() throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        var environment = new HashMap<String, String>();
        environment.put("PATH", bin.toString());
        if (WINDOWS) environment.put("SystemRoot", System.getenv("SystemRoot"));
        var spec = new LaunchSpec("java", List.of("-version"), CWD, environment, STOP);
        var supervisor = new LocalProcessSupervisor();

        var handle = supervisor.launch("t13-bare-name", spec);
        awaitDead(handle.pid());

        assertEquals(Integer.valueOf(0), supervisor.endFacts("t13-bare-name").exitCode(),
            "a resolved program is the one that was started");
        supervisor.release("t13-bare-name");
    }

    /** A spec that overrides nothing is resolved against the environment the server itself runs in. */
    @Test void resolvesABareNameThroughTheAmbientPathWhenTheSpecOverridesNothing() throws Exception {
        var spec = new LaunchSpec("java", List.of("-version"), CWD, Map.of(), STOP);
        var supervisor = new LocalProcessSupervisor();

        var handle = supervisor.launch("t13-ambient-path", spec);
        awaitDead(handle.pid());

        supervisor.release("t13-ambient-path");
    }

    @Test void stopsAProcessThatIgnoresSigterm() throws Exception {
        assumeFalse(WINDOWS, "Windows has no SIGTERM to ignore; destroy() always terminates");
        var supervisor = new LocalProcessSupervisor();
        var spec = new LaunchSpec("sh", List.of("-c", "trap '' TERM; sleep 30"), CWD, Map.of(),
            Duration.ofMillis(400));
        var handle = supervisor.launch("t13-stubborn", spec);
        var stopped = assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("t13-stubborn"));
        assertTrue(EnumSet.of(StopOutcome.Method.FORCE_KILL, StopOutcome.Method.TERMINATE)
            .contains(stopped.method()), "unexpected " + stopped.method());
        assertFalse(alive(handle.pid()));
    }

    private static boolean alive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private record OwnedProcess(long pid, Instant start, ProcessHandle handle, String label) {}

    private static OwnedProcess remember(List<OwnedProcess> owned, ProcessHandle handle, String label) {
        var previous = owned.stream().filter(p -> p.pid() == handle.pid()).findFirst();
        if (previous.isPresent()) return previous.get();
        Instant start = handle.info().startInstant().orElseThrow(() ->
            new AssertionError("cannot establish start identity for owned pid " + handle.pid()));
        var item = new OwnedProcess(handle.pid(), start, handle, label); owned.add(item);
        System.out.println("IDENTITY label=" + label + " pid=" + item.pid() + " start=" + start
            + " command=" + handle.info().command().map(c -> Path.of(c).getFileName().toString()).orElse("unknown"));
        handle.onExit().thenAccept(exited -> System.out.println("EXIT label=" + label + " pid=" + exited.pid() + " at=" + Instant.now()));
        return item;
    }

    private static OwnedProcess awaitWorker(ProcessHandle parent, List<OwnedProcess> owned) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            for (ProcessHandle child : parent.descendants().toList()) {
                if (!child.isAlive()) continue;
                String command = child.info().command().orElse("");
                var item = remember(owned, child, "descendant");
                String name = command.isEmpty() ? "" : Path.of(command).getFileName().toString().toLowerCase(Locale.ROOT);
                if (WINDOWS ? name.equals("ping.exe") : name.equals("sleep")) {
                    assertTrue(item.handle().isAlive());
                    System.out.println("WORKER kind=" + name + " pid=" + item.pid() + " start=" + item.start());
                    return item;
                }
            }
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("fixture never exposed the actual live PING/sleep worker");
    }

    private static void awaitDead(long pid) throws InterruptedException {
        for (int attempt = 0; attempt < 100 && alive(pid); attempt++) Thread.sleep(50);
        assertFalse(alive(pid), "process " + pid + " survived the stop");
    }

    private static void trace(String stage, OwnedProcess owned) {
        boolean listed;
        try (var processes = ProcessHandle.allProcesses()) { listed = processes.anyMatch(h -> h.pid() == owned.pid()); }
        var live = ProcessHandle.of(owned.pid());
        System.out.println("OBS at=" + Instant.now() + " stage=" + stage + " pid=" + owned.pid()
            + " start=" + owned.start() + " heldAlive=" + owned.handle().isAlive()
            + " lookupAlive=" + live.map(ProcessHandle::isAlive).orElse(false) + " jvmListed=" + listed);
    }

    private static void assertNoProcessWithPid(OwnedProcess owned) throws Exception {
        assertFalse(owned.handle().isAlive(), "live owned process " + owned.pid() + " cannot be classified as gone");
        long begin = System.nanoTime(), deadline = begin + TimeUnit.SECONDS.toNanos(3);
        boolean listed;
        do {
            assertFalse(owned.handle().isAlive(), "owned process became live while checking enumeration");
            try (var processes = ProcessHandle.allProcesses()) { listed = processes.anyMatch(h -> h.pid() == owned.pid()); }
            if (!listed) break;
            if (System.nanoTime() >= deadline) break;
            Thread.sleep(25);
        } while (true);
        System.out.println("ENUM pid=" + owned.pid() + " at=" + Instant.now() + " listed=" + listed
            + " elapsed_ms=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-begin));
        assertFalse(listed, "a process with pid " + owned.pid() + " is still listed by the JVM");
        if (!WINDOWS) return;
        var verification = new ProcessBuilder("tasklist", "/FI", "PID eq " + owned.pid(), "/NH", "/FO", "CSV")
            .redirectErrorStream(true).start();
        var verificationStart = verification.info().startInstant();
        System.out.println("TASKLIST identity_pid=" + verification.pid() + " start=" + verificationStart.orElse(null));
        try {
            assertTrue(verification.waitFor(10, TimeUnit.SECONDS), "tasklist did not answer");
            assertEquals(0, verification.exitValue(), "tasklist failed");
            String listing = new String(verification.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(listing.contains("\"" + owned.pid() + "\""), "tasklist still reports pid " + owned.pid() + ": " + listing);
            System.out.println("TASKLIST target_pid=" + owned.pid() + " at=" + Instant.now() + " listed=false");
        } finally {
            if (verification.isAlive()) {
                var current = ProcessHandle.of(verification.pid());
                if (verificationStart.isPresent() && current.flatMap(h -> h.info().startInstant()).equals(verificationStart)) {
                    verification.destroyForcibly(); verification.waitFor(5, TimeUnit.SECONDS);
                } else throw new AssertionError("cannot safely identify timed-out tasklist process");
            }
            verification.getInputStream().close();
        }
    }

    /** Never signal a process unless both the recorded PID and OS start time still match. */
    private static void cleanupOwned(List<OwnedProcess> owned) throws Exception {
        var problems = new ArrayList<String>();
        // A failed setup can leave children that were not reached by awaitWorker. Capture only while
        // the recorded parent is still the same live process; unknown identities are never signalled.
        for (var parent : List.copyOf(owned)) {
            var current = ProcessHandle.of(parent.pid());
            if (!parent.handle().isAlive() || current.isEmpty() || !current.get().isAlive()
                || !current.get().info().startInstant().equals(java.util.Optional.of(parent.start()))) continue;
            for (var child : current.get().descendants().toList()) {
                if (!child.isAlive()) continue;
                try { remember(owned, child, "cleanup-discovered"); }
                catch (AssertionError unknown) { problems.add("cannot identify cleanup descendant " + child.pid()); }
            }
        }
        for (int index = owned.size()-1; index >= 0; index--) {
            var item = owned.get(index); var current = ProcessHandle.of(item.pid());
            if (!item.handle().isAlive()) { trace("cleanup-dead", item); continue; }
            if (current.isEmpty() || !current.get().isAlive() || !current.get().info().startInstant().equals(java.util.Optional.of(item.start()))) {
                problems.add("cannot safely identify live pid " + item.pid()); continue;
            }
            System.out.println("CLEANUP signal pid=" + item.pid() + " start=" + item.start());
            current.get().destroyForcibly();
            try { item.handle().onExit().get(5, TimeUnit.SECONDS); }
            catch (Exception failure) { problems.add("owned pid did not exit: " + item.pid()); }
            if (item.handle().isAlive()) problems.add("owned pid survived cleanup: " + item.pid());
            trace("cleanup-after", item);
        }
        assertTrue(problems.isEmpty(), String.join("; ", problems));
    }

    /**
     * A launcher in the shape that uncovers RT-03: it forks one long-running worker, prints the worker's
     * pid so the test can clean up after a failure, and exits without waiting for it.
     *
     * <p>It is a separate JVM on purpose. A child that shares this JVM could not model "the parent died
     * first", and the supervisor has to face exactly that state.
     */
    public static final class ParentThatExits {
        public static void main(String[] args) throws Exception {
            var child = new ProcessBuilder(args)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
            System.out.println(child.pid());
            System.out.flush();
            // The parent waits until the test has recorded child and worker identities.
            System.in.read();
            // halt: no shutdown hook may take the worker down with the parent.
            Runtime.getRuntime().halt(0);
        }
    }
}
