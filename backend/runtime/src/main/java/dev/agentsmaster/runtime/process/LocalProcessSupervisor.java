package dev.agentsmaster.runtime.process;

import dev.agentsmaster.runtime.RuntimeIo;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Supervises plain child processes, for hosts without systemd (Windows, developer machines).
 *
 * <p>The supervisor owns the whole tree, not the one process it started. A launcher that forks a worker and
 * exits is an ordinary shape, and {@link Process#isAlive()} answers only for the launcher: reporting that as
 * "the run is gone" is exactly how a still-writing worker gets orphaned and its slot released. Every
 * question here — {@link #stop}, {@link #present}, {@link #endFacts} — is therefore answered from one
 * recursive look at the group, never from the root alone.
 *
 * <p>The tree is rebuilt by walking {@link ProcessHandle#children()} from the root handle on every question,
 * instead of being snapshotted once while the root is still alive. That walk is what keeps an orphan
 * visible: on Windows a dead process keeps its pid in its children's parent field and the JDK still answers
 * {@code children()} for that pid, so the tree survives its root. Only {@code parent()}, which resolves the
 * other direction through a live handle, comes back empty — deriving the same edges from
 * {@link ProcessHandle#allProcesses()} was measured at multi-second cost per look and answered nothing for
 * a dead level.
 *
 * <p>A start time travelling with the root is what separates "my descendant" from "a process that inherited
 * a recycled pid". Windows has no signal to send, so {@code destroy()} already terminates; the {@code
 * taskkill /T /F} fallback exists for a tree the Java handles cannot reap.
 *
 * <p>A program is resolved before the OS is asked to start it. That lookup is not an optimisation: it is
 * the only moment this class can prove that no child exists, and its absence is what a caller needs to
 * settle a claimed run that never spawned instead of waiting forever for a stop proof.
 */
public final class LocalProcessSupervisor implements ProcessSupervisor {

    private static final boolean WINDOWS = System.getProperty("os.name", "")
        .toLowerCase(Locale.ROOT).startsWith("windows");
    private static final Duration POLL = Duration.ofMillis(25);
    private static final Duration MIN_FORCE_WINDOW = Duration.ofMillis(500);
    private static final Duration MAX_FORCE_WINDOW = Duration.ofSeconds(5);
    private static final Duration TASKKILL_TIMEOUT = Duration.ofSeconds(5);
    /**
     * Slack for the one case where the OS will not report when the root started. The pid is captured
     * before the clock is read, so a child can be a few milliseconds older than {@code startedAt}; treating
     * that as PID reuse would hide a real child, which is the failure this class exists to prevent.
     */
    private static final Duration UNKNOWN_START_TOLERANCE = Duration.ofSeconds(2);
    /** What Windows appends to a bare command name; only consulted when the name has no suffix of its own. */
    private static final String DEFAULT_PATHEXT = ".COM;.EXE;.BAT;.CMD";

    private final Map<String, LocalRun> runs = new ConcurrentHashMap<>();

    @FunctionalInterface
    interface Launcher { Process start(ProcessBuilder builder) throws IOException; }
    private final Launcher launcher;
    private final java.util.function.LongFunction<Optional<ProcessHandle>> processLookup;
    public LocalProcessSupervisor() { this(ProcessBuilder::start); }
    LocalProcessSupervisor(Launcher launcher) { this(launcher, ProcessHandle::of); }
    /** Test-only current-PID view; production always asks ProcessHandle.of, never accepts an owner flag. */
    LocalProcessSupervisor(Launcher launcher, java.util.function.LongFunction<Optional<ProcessHandle>> processLookup) {
        this.launcher = Objects.requireNonNull(launcher);
        this.processLookup = Objects.requireNonNull(processLookup);
    }

    @Override
    public RunHandle launch(String runId, LaunchSpec spec) { return prepareLaunch(runId, spec).get(); }

    @Override
    public java.util.function.Supplier<RunHandle> prepareLaunch(String runId, LaunchSpec spec) {
        String unitName = ProcessSupervisor.unitName(runId);
        Objects.requireNonNull(spec, "spec");
        var run = new LocalRun(spec, new RunHandle(runId, unitName, Instant.now(), null), processLookup);
        if (runs.putIfAbsent(runId, run) != null)
            throw new IllegalStateException("Run is already supervised: " + runId);
        var invoked = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (!invoked.compareAndSet(false, true))
                throw new IllegalStateException("Launch invocation already used");
            try {
                if (resolveExecutable(spec) == null)
                    throw new LaunchRefusedException(LaunchRefusedException.Reason.EXECUTABLE_MISSING,
                        "Cannot launch " + unitName + ": no executable found for " + spec.executable());
                var argv = new ArrayList<String>(spec.arguments().size() + 1);
                argv.add(spec.executable()); argv.addAll(spec.arguments());
                var builder = new ProcessBuilder(argv).directory(spec.workingDirectory().toFile())
                    .redirectErrorStream(false);
                builder.environment().putAll(spec.environment());
                var entry = LaunchEntry.capture(spec.executable());
                Process process = Objects.requireNonNull(launcher.start(builder));
                // Publish the actual Process BEFORE inspecting optional metadata, so an observation
                // failure cannot orphan a process which did start.
                synchronized (run) {
                    run.process = process;
                    run.handle = new RunHandle(runId, unitName, Instant.now(), process.pid());
                    run.entry = entry;
                    run.drainProcess = new OutputDrainProcess(process);
                    Optional<Instant> started;
                    try { started = process.info().startInstant(); }
                    catch (RuntimeException unreadable) { started = Optional.empty(); }
                    run.startObserved = started.isPresent();
                    run.groupStart = started.orElseGet(() -> run.handle.startedAt().minus(UNKNOWN_START_TOLERANCE));
                    run.state = LaunchState.ACCEPTED;
                }
                return run.handle;
            } catch (LaunchRefusedException refused) {
                runs.remove(runId, run);
                throw refused;
            } catch (IOException failure) {
                synchronized (run) { run.state = LaunchState.UNRESOLVED_FAILURE; }
                throw new UncheckedIOException("Cannot launch " + unitName, failure);
            } catch (RuntimeException | Error failure) {
                synchronized (run) { run.state = LaunchState.UNRESOLVED_FAILURE; }
                throw failure;
            }
        };
    }

    /**
     * Takes the whole group down and confirms it, whether or not the root is still alive.
     *
     * <p>The root's own exit is not a stop: its descendants are looked up first, and a group proven empty
     * only reports {@link StopOutcome.Method#ALREADY_EXITED} when that is the truth. A host that cannot be
     * enumerated is reported as unconfirmed — an unreadable process table is not evidence of absence.
     */
    @Override
    public StopOutcome stop(String runId) { return stopOwned(runId, false); }

    @Override
    public StopOutcome stopForOutputDrain(String runId) { return stopOwned(runId, true); }

    private StopOutcome stopOwned(String runId, boolean preserveOutput) {
        var run = runs.get(runId);
        if (run == null) return StopOutcome.unconfirmed("no supervised process for run " + runId);
        boolean requestedDrain = preserveOutput;
        synchronized (run) {
            if (preserveOutput && run.drainOwnership != DrainOwnership.ENDED)
                run.drainOwnership = DrainOwnership.READING;
            if (run.state != LaunchState.ACCEPTED)
                return StopOutcome.unconfirmed("launch invocation still pending or unresolved");
            preserveOutput |= run.drainOwnership == DrainOwnership.READING;
        }
        var process = run.process;
        var members = members(run, preserveOutput);
        if (groupGone(run, members))
            return finishStop(run, StopOutcome.Method.ALREADY_EXITED, requestedDrain);
        long deadline = System.nanoTime() + run.spec.stopTimeout().toNanos();
        boolean handleSignals = preserveOutput || run.drainUsed;
        if (handleSignals) run.drainProcess.signal(false);
        else process.destroy();
        signalMembers(run, members.orElse(List.of()), false);
        if (awaitGone(run, deadline, preserveOutput)) return finishStop(run, StopOutcome.Method.TERMINATE, requestedDrain);
        // Re-read before escalating: a process forked while the tree was being signalled is still ours.
        var survivors = members(run, preserveOutput).orElseGet(() -> members.orElse(List.of()));
        signalMembers(run, survivors, true);
        if (handleSignals) run.drainProcess.signal(true);
        else process.destroyForcibly();
        boolean taskkillAttempted = WINDOWS && (!handleSignals || run.drainProcess.matchesLiveIdentity());
        if (taskkillAttempted) taskkill(process.pid());
        long forceDeadline = System.nanoTime() + forceWindow(run.spec.stopTimeout()).toNanos();
        if (awaitGone(run, forceDeadline, preserveOutput))
            return finishStop(run, taskkillAttempted ? StopOutcome.Method.TASKKILL : StopOutcome.Method.FORCE_KILL, requestedDrain);
        // Only the final look decides which doubt is reported: an unreadable table is not a live tree.
        return members(run, preserveOutput).isEmpty()
            ? StopOutcome.unconfirmed("cannot enumerate the process tree of " + run.handle.unitName()
                + ", so its stop cannot be confirmed")
            : StopOutcome.unconfirmed("tree of " + run.handle.unitName() + " still alive after "
                + run.spec.stopTimeout() + " plus the force window");
    }

    /** Drops the run's own record. After this, {@link #present} answers "cannot prove" rather than "gone". */
    @Override
    public void release(String runId) {
        var run = runs.get(runId);
        if (run == null) return;
        synchronized (run) {
            if (run.state != LaunchState.ACCEPTED || run.drainOwnership == DrainOwnership.READING || run.finalizing
                    || (run.drainUsed && (!run.groupStopConfirmed || !run.streamsClosed || !groupGone(run,members(run,true)))))
                throw new IllegalStateException("Local supervision is not ready for release");
            runs.remove(runId, run);
        }
    }

    @Override
    public OutputFinalization finishOutputDrain(String runId, Duration budget) {
        Objects.requireNonNull(budget);
        if (budget.isNegative()) throw new IllegalArgumentException("Negative finalization budget");
        var run = runs.get(runId);
        if (run == null) return OutputFinalization.NOT_REQUIRED;
        java.util.concurrent.CompletableFuture<Boolean> finished;
        synchronized (run) {
            run.drainOwnership = DrainOwnership.ENDED;
            run.drainUsed = true; // finish can win before the delayed stop ever requests read ownership
            if (run.state != LaunchState.ACCEPTED || !run.groupStopConfirmed || !groupGone(run,members(run,true)))
                return OutputFinalization.UNKNOWN;
            if (run.streamsClosed) return OutputFinalization.COMPLETED;
            if (!run.finalizing) {
                run.finalizing = true;
                finished = new java.util.concurrent.CompletableFuture<>();
                run.finalization = finished;
                var completion = finished;
                Process process = run.process;
                Thread worker = Thread.ofVirtual().name("local-owned-pipe-finalizer").unstarted(() -> {
                    boolean complete = false;
                    try {
                        boolean closed = true;
                        for (var stream : new java.io.Closeable[] {
                                process.getOutputStream(), process.getInputStream(), process.getErrorStream() }) {
                            try { stream.close(); }
                            catch (IOException | RuntimeException failure) { closed = false; }
                        }
                        complete = closed;
                    } finally {
                        synchronized (run) {
                            run.finalizing = false;
                            if (complete) run.streamsClosed = true;
                        }
                        completion.complete(complete);
                    }
                });
                try { worker.start(); }
                catch (RuntimeException | Error unavailable) {
                    run.finalizing = false;
                    completion.complete(false);
                    return OutputFinalization.UNKNOWN;
                }
            } else finished = run.finalization;
        }
        try {
            return finished.get(budget.toNanos(), TimeUnit.NANOSECONDS)
                ? OutputFinalization.COMPLETED : OutputFinalization.UNKNOWN;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return OutputFinalization.UNKNOWN;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unknown) {
            return OutputFinalization.UNKNOWN; // retain this exact closer, not a cancelled Future
        }
    }

    @Override public Optional<LaunchEntry> startedEntry(String runId) {
        var run = runs.get(runId);
        if (run == null || run.state != LaunchState.ACCEPTED) return Optional.empty();
        var observed = run.entry.filter(LaunchEntry::unchanged);
        return runs.get(runId) == run ? observed : Optional.empty();
    }

    /**
     * Facts of a run that ended as a group. A root that exited while a descendant still writes is not an
     * ended run: its exit code is a fact about the launcher, not about the work.
     */
    @Override
    public EndFacts endFacts(String runId) {
        var run = runs.get(runId);
        if (run == null || run.state != LaunchState.ACCEPTED) return EndFacts.unknown();
        var process = run.process;
        var members = members(run, run.drainUsed);
        boolean groupAlive = process.isAlive() || members.map(live -> !live.isEmpty()).orElse(true);
        if (groupAlive) return new EndFacts(null, null, null, null, run.handle.startedAt(), null);
        // signal stays null on every platform here: Windows has none, and exitValue() cannot tell a
        // process that called exit(143) from one that was killed by SIGTERM.
        return new EndFacts(process.exitValue(), null, null, null, run.handle.startedAt(), run.endedAt);
    }

    /**
     * Presence means "the group still has a member", not "the launcher is alive". After a restart the map
     * is empty and the answer is {@code EMPTY} on purpose: a plain child process leaves nothing behind that
     * a new JVM could ask about, and guessing "gone" would settle a run that may still be writing.
     */
    @Override
    public java.util.Optional<Boolean> present(String runId) {
        var run = runs.get(runId);
        if (run == null || run.state != LaunchState.ACCEPTED) return java.util.Optional.empty();
        var members = members(run, run.drainUsed);
        if (members.isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.of(run.process.isAlive() || !members.get().isEmpty());
    }

    /**
     * Pipes of a supervised run. Deliberately not on {@link ProcessSupervisor}: only an implementation that
     * holds the process can hand out its streams, and the protocol layer (T1.4) owns draining them.
     */
    public RuntimeIo io(String runId) {
        var run = runs.get(runId);
        if (run == null || run.state != LaunchState.ACCEPTED) throw new IllegalArgumentException("Run is not supervised: " + runId);
        var process = run.process;
        return new RuntimeIo() {
            @Override public OutputStream stdin() { return process.getOutputStream(); }
            @Override public InputStream stdout() { return process.getInputStream(); }
            @Override public InputStream stderr() { return process.getErrorStream(); }
        };
    }

    /**
     * The file the OS would run for this spec, or null when no candidate exists at all.
     *
     * <p>Both shapes are resolved here because the OS treats them differently: a name containing a
     * separator is a single path (relative to the directory the child would get), while a bare name is
     * searched along the child's own PATH and, on Windows, with each PATHEXT suffix appended. The result
     * is evidence of existence only -- the launch still passes the original argv, so the child is asked
     * for exactly the name the spec chose, not for a rewritten one.
     */
    private static Path resolveExecutable(LaunchSpec spec) {
        String executable = spec.executable();
        if (executable.indexOf('/') >= 0 || executable.indexOf('\\') >= 0) {
            Path named;
            try {
                named = Path.of(executable);
            } catch (InvalidPathException malformed) {
                return null; // no file can carry this name, so nothing can be started
            }
            if (named.getFileName() == null) return null; // a filesystem root is not a program
            Path base = named.isAbsolute() ? named : spec.workingDirectory().resolve(named);
            // Windows appends .exe to a command line without an extension, so an explicit path without one
            // is still startable and must not be reported as missing.
            for (String suffix : nameSuffixes(named.getFileName().toString(), spec.environment())) {
                Path candidate = suffix.isEmpty() ? base : base.resolveSibling(base.getFileName() + suffix);
                if (isLaunchableFile(candidate)) return candidate;
            }
            return null;
        }
        String searchPath = environment(spec.environment(), "PATH");
        if (searchPath == null) searchPath = System.getenv("PATH");
        if (searchPath == null || searchPath.isBlank()) return null;
        var suffixes = nameSuffixes(executable, spec.environment());
        for (String entry : searchPath.split(Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) continue; // an empty entry names no directory that could hold a program
            Path directory;
            try {
                directory = Path.of(entry.trim());
            } catch (InvalidPathException malformed) {
                continue;
            }
            if (!directory.isAbsolute()) directory = spec.workingDirectory().resolve(directory);
            for (String suffix : suffixes) {
                Path candidate = directory.resolve(executable + suffix);
                if (isLaunchableFile(candidate)) return candidate;
            }
        }
        return null;
    }

    /**
     * The name as written, then its PATHEXT forms on Windows. A name that already ends with a searchable
     * extension is used as it is, which is what the OS search does too.
     */
    private static List<String> nameSuffixes(String executable, Map<String, String> overrides) {
        if (!WINDOWS) return List.of("");
        String pathext = environment(overrides, "PATHEXT");
        if (pathext == null) pathext = System.getenv("PATHEXT");
        if (pathext == null || pathext.isBlank()) pathext = DEFAULT_PATHEXT;
        String upper = executable.toUpperCase(Locale.ROOT);
        var suffixes = new ArrayList<String>();
        suffixes.add("");
        for (String suffix : pathext.split(";")) {
            if (suffix.isBlank()) continue;
            String trimmed = suffix.trim();
            if (upper.endsWith(trimmed.toUpperCase(Locale.ROOT))) return List.of("");
            suffixes.add(trimmed);
        }
        return suffixes;
    }

    /** The spec's own value wins over the server's environment; Windows variable names ignore case. */
    private static String environment(Map<String, String> overrides, String name) {
        String exact = overrides.get(name);
        if (exact != null || !WINDOWS) return exact;
        for (var entry : overrides.entrySet())
            if (entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
        return null;
    }

    /**
     * Whether the OS would accept this path as a program. Windows ignores the execute bit but still needs a
     * regular file; POSIX needs both, and a directory must never pass for a program.
     */
    private static boolean isLaunchableFile(Path path) {
        return Files.isRegularFile(path) && Files.isExecutable(path);
    }

    private StopOutcome finishStop(LocalRun run, StopOutcome.Method method, boolean requestedDrain) {
        // Final confirmation must include every retained original member even after read ownership
        // ended. An ended reader cannot turn an alive/reparented child into ALREADY_EXITED.
        if (run.drainUsed && !groupGone(run,members(run,true)))
            return StopOutcome.unconfirmed("known original process group remains unproven");
        run.endedAt = Instant.now();
        synchronized (run) { run.groupStopConfirmed = true; }
        if (requestedDrain && run.drainOwnership != DrainOwnership.ENDED) return StopOutcome.stopped(method);
        synchronized (run) {
            if (run.drainOwnership == DrainOwnership.READING) return StopOutcome.unconfirmed("output drain still owned by its caller");
        }
        // A later stop-only reconciliation owns cleanup after a failed/abandoned original drain.
        if (run.drainUsed && finishOutputDrain(run.handle.runId(), forceWindow(run.spec.stopTimeout()))
                != OutputFinalization.COMPLETED)
            return StopOutcome.unconfirmed("local stream cleanup has not completed");
        return StopOutcome.stopped(method);
    }

    /** Confirmation needs the root gone and a fresh look at the group to find no live member at all. */
    private static boolean awaitGone(LocalRun run, long deadlineNanos, boolean preserveOutput) {
        while (true) {
            var members = members(run, preserveOutput);
            if (groupGone(run, members)) return true;
            if (System.nanoTime() >= deadlineNanos) return false;
            try {
                Thread.sleep(POLL.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * Every live member of the run's tree, deepest first, or {@code EMPTY} when the host cannot be
     * enumerated at all.
     *
     * <p>The walk starts at the root handle and descends through {@link ProcessHandle#children()}. That is
     * the only source that survives the state this class exists for: on Windows the parent pid stays in
     * every child's entry after the parent exits, and the JDK still answers {@code children()} for that pid
     * — only {@code parent()}, which resolves the other direction through a live handle, returns empty.
     * Building the same edges from {@code allProcesses()} + {@code parent()} instead was measured at
     * multi-second cost for a few hundred processes, because every {@code parent()} opens a handle, and it
     * answers nothing at all once the parent is gone.
     */
    private static Optional<List<ProcessHandle>> members(LocalRun run, boolean preserveOutput) {
        // Output ownership and group membership are independent. ENDED only ends the former.
        if (!preserveOutput && !run.drainUsed) return liveMembers(run);
        synchronized (run) {
            run.drainUsed = true;
            try {
                if (!drainRootOwned(run)) return Optional.empty();
                var root = run.drainProcess.originalHandle().orElseThrow();
                var current = new ArrayList<ProcessHandle>();
                collectDrainDeepestFirst(run, root, run.groupStart, new HashSet<>(), current);
                // Do not accept children discovered through an already-reused root PID. Recheck
                // after enumeration before caching or signalling any of this look's discoveries.
                if (!drainRootOwned(run)) return Optional.empty();
                for (var member : current) {
                    if (!member.isAlive()) continue;
                    Instant started = member.info().startInstant().orElseThrow();
                    run.drainMembers.putIfAbsent(member, started);
                }
                var live = new ArrayList<ProcessHandle>();
                for (var entry : run.drainMembers.entrySet()) {
                    var member = entry.getKey();
                    if (!member.isAlive()) continue;
                    if (!member.info().startInstant().filter(entry.getValue()::equals).isPresent())
                        return Optional.empty(); // live but cannot prove this original member's identity
                    live.add(member);
                }
                return Optional.of(live);
            } catch (RuntimeException unreadable) { return Optional.empty(); }
        }
    }

    private static boolean drainRootOwned(LocalRun run) {
        if (!run.startObserved) return false;
        var root = run.drainProcess.originalHandle().orElseThrow();
        return root.pid() == run.handle.pid() && handlePidStillOwned(run,root,run.groupStart);
    }

    private static boolean handlePidStillOwned(LocalRun run, ProcessHandle original, Instant started) {
        if (original.isAlive())
            return original.info().startInstant().filter(started::equals).isPresent();
        var current = run.processLookup.apply(original.pid());
        if (current.isEmpty()) return true; // preserve dead-parent orphan discovery when no PID reuse
        return current.get().pid() == original.pid()
            && current.get().info().startInstant().filter(started::equals).isPresent();
    }

    private static void collectDrainDeepestFirst(LocalRun run, ProcessHandle parent, Instant parentStart,
                                                 Set<Long> seen, List<ProcessHandle> out) {
        if (!handlePidStillOwned(run,parent,parentStart)) throw new IllegalStateException("parent PID ownership changed");
        for (var child : parent.children().toList()) {
            if (!seen.add(child.pid())) continue;
            Instant started = child.info().startInstant().orElseThrow();
            if (started.isBefore(run.groupStart)) continue;
            // Each intermediate parent can exit/reuse too; never descend solely by its stale PID.
            collectDrainDeepestFirst(run,child,started,seen,out);
            if (child.isAlive()) out.add(child);
        }
        if (!handlePidStillOwned(run,parent,parentStart)) throw new IllegalStateException("parent PID ownership changed");
    }

    private static boolean groupGone(LocalRun run, Optional<List<ProcessHandle>> members) {
        if (members.isEmpty() || !members.get().isEmpty() || run.process.isAlive()) return false;
        if (!run.drainUsed) return true;
        try {
            return !run.drainProcess.originalHandle().orElseThrow().isAlive();
        } catch (RuntimeException unreadable) { return false; }
    }

    private static void signalMembers(LocalRun run, List<ProcessHandle> members, boolean force) {
        for (var member : members) {
            if (run.drainUsed) synchronized (run) {
                Instant original = run.drainMembers.get(member);
                try {
                    if (original == null || !member.isAlive()
                            || !member.info().startInstant().filter(original::equals).isPresent()) continue;
                } catch (RuntimeException unreadable) { continue; }
            }
            // Native ProcessHandle checks captured PID/startTime again at the actual signal.
            if (force) member.destroyForcibly(); else member.destroy();
        }
    }

    private static Optional<List<ProcessHandle>> liveMembers(LocalRun run) {
        try {
            if (recycled(run)) return Optional.empty();
            var ordered = new ArrayList<ProcessHandle>();
            collectDeepestFirst(run.process.toHandle(), run.groupStart, new HashSet<>(), ordered);
            return Optional.of(ordered);
        } catch (RuntimeException unreadable) {
            // A process table this JVM may not read proves nothing about the group.
            return Optional.empty();
        }
    }

    /**
     * A pid cannot be trusted once its number belongs to a newer process: the children it reports are that
     * stranger's, and the group this run launched is already gone. The safe answer is "cannot prove", not
     * "stopped" — a stop must never release a slot on a guess.
     */
    private static boolean recycled(LocalRun run) {
        if (!run.startObserved) return false;
        return run.processLookup.apply(run.handle.pid())
            .flatMap(handle -> handle.info().startInstant())
            .map(started -> started.isAfter(run.groupStart.plus(UNKNOWN_START_TOLERANCE)))
            .orElse(false);
    }

    /**
     * @param groupStart when the root started; a member older than this carries a recycled pid and is not
     *     ours. Without it a stop could kill a stranger that inherited the number.
     */
    private static void collectDeepestFirst(ProcessHandle parent, Instant groupStart,
                                            Set<Long> seen, List<ProcessHandle> out) {
        for (var child : parent.children().toList()) {
            if (!seen.add(child.pid())) continue;
            var started = child.info().startInstant();
            if (started.isPresent() && started.get().isBefore(groupStart)) continue;
            // Descend first: a child must be signalled before the parent that owns it disappears.
            collectDeepestFirst(child, groupStart, seen, out);
            if (child.isAlive()) out.add(child);
        }
    }

    private static void taskkill(long pid) {
        try {
            var killer = new ProcessBuilder("taskkill", "/T", "/F", "/PID", Long.toString(pid))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
            killer.getOutputStream().close();
            if (!killer.waitFor(TASKKILL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) killer.destroyForcibly();
        } catch (IOException e) {
            // Best effort only: confirmation still comes from the handle checks, never from taskkill's exit.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Duration forceWindow(Duration stopTimeout) {
        if (stopTimeout.compareTo(MIN_FORCE_WINDOW) < 0) return MIN_FORCE_WINDOW;
        return stopTimeout.compareTo(MAX_FORCE_WINDOW) > 0 ? MAX_FORCE_WINDOW : stopTimeout;
    }

    private enum DrainOwnership { NOT_REQUESTED, READING, ENDED }

    private enum LaunchState { STARTING, ACCEPTED, UNRESOLVED_FAILURE }

    private static final class LocalRun {
        final LaunchSpec spec;
        volatile RunHandle handle;
        volatile Process process;
        volatile OutputDrainProcess drainProcess;
        volatile LaunchState state = LaunchState.STARTING;
        volatile Optional<LaunchEntry> entry = Optional.empty();
        Instant groupStart;
        boolean startObserved;
        volatile Instant endedAt;
        volatile DrainOwnership drainOwnership = DrainOwnership.NOT_REQUESTED;
        boolean groupStopConfirmed, streamsClosed, finalizing;
        volatile boolean drainUsed;
        final Map<ProcessHandle, Instant> drainMembers = new java.util.LinkedHashMap<>();
        final java.util.function.LongFunction<Optional<ProcessHandle>> processLookup;
        java.util.concurrent.CompletableFuture<Boolean> finalization;

        LocalRun(LaunchSpec spec, RunHandle handle, java.util.function.LongFunction<Optional<ProcessHandle>> processLookup) {
            this.spec = spec;
            this.handle = handle;
            this.processLookup = processLookup;
        }
    }
}
