package dev.agentsmaster.runtime.process;

import dev.agentsmaster.runtime.RuntimeIo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Supervises runs as transient systemd user units, so the unit — not this JVM — owns the process group.
 *
 * <p>A returned handle means "the launch command was submitted", never "the workload started".
 * {@code systemd-run --pipe} stays alive for as long as the unit runs and reports the unit's own exit
 * status, so its exit code is a result, not a startup verdict: reading it as one would kill live runs.
 * Readiness is a handshake over the pipes, or a unit lookup done by the caller — T1.4 wires it.
 *
 * <p>Because the launcher holds the pipes, {@link #launch} must not wait for it. Starting it synchronously
 * would block for the whole turn and leave nobody draining the CLI's stdout — the CLI would stall on a
 * full pipe. So the launcher process is started and kept, and {@link #io} hands its streams to the
 * protocol layer.
 *
 * <p>Unit properties, each load-bearing: {@code Type=exec} keeps the unit active only once the command
 * really started, {@code Restart=no} stops a crash from masking a requested stop, {@code
 * KillMode=control-group} makes a stop take the whole cgroup (not just the main pid), and
 * {@code BindsTo=mc-web.service} ties the run's lifetime to the web service.
 *
 * <p>An {@code ActiveState} is a claim about the unit, and a unit can be {@code inactive} while a process it
 * started is still alive — a {@code BindsTo} dependency that died is the ordinary way there. So every
 * question ({@link #stop}, {@link #present}, {@link #endFacts}) is answered by the same judgement: the
 * unit state <em>and</em> {@link CgroupGroupReader}'s recursive read of the unit's cgroup.
 */
public final class SystemdProcessSupervisor implements ProcessSupervisor {

    /**
     * The unit a run is bound to by default: every run dies with the web service, because a run outliving
     * it would be an unowned process group. It must exist in the same user manager -- see
     * {@link #SystemdProcessSupervisor(CommandRunner, Launcher, String)}.
     */
    public static final String SERVICE_DEPENDENCY = "mc-web.service";

    private static final String LAUNCH = "systemd-run";
    private static final String CONTROL = "systemctl";
    private static final Duration POLL = Duration.ofMillis(25);
    private static final Duration MIN_CONFIRM_WINDOW = Duration.ofMillis(200);
    private static final Duration MAX_CONFIRM_WINDOW = Duration.ofSeconds(2);
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration ENTRY_QUERY_TIMEOUT = Duration.ofMillis(350);
    private static final Duration ENTRY_STARTUP_WINDOW = Duration.ofMillis(500);
    private static final Duration ENTRY_LOOKUP_BUDGET = Duration.ofMillis(1_300);
    /** Budget for a unit this JVM did not launch: no spec exists to ask, and a restart cannot guess. */
    private static final Duration DEFAULT_STOP_BUDGET = Duration.ofSeconds(10);
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    /** A unit in either state has stopped claiming to run; whether anything is left is the cgroup's answer. */
    private static final Set<String> SETTLED = Set.of("inactive", "failed");

    private final CommandRunner commands;
    private final CommandRunner entryCommands;
    private final Launcher launcher;
    /** Empty means "no BindsTo"; a name must be an existing unit in this user manager. */
    private final String serviceDependency;
    private final Duration foreignStopBudget;
    /** The kernel's view of the unit's group; the unit state alone is a claim, not a proof. */
    private final CgroupGroupReader groups;
    private final Map<String, Supervised> supervised = new ConcurrentHashMap<>();

    public SystemdProcessSupervisor() { this(SERVICE_DEPENDENCY); }

    public SystemdProcessSupervisor(CommandRunner commands) { this(commands, systemLauncher()); }

    public SystemdProcessSupervisor(CommandRunner commands, Launcher launcher) {
        this(commands, launcher, SERVICE_DEPENDENCY);
    }

    /**
     * The production entry point: the account's own user manager, with the binding target injected.
     *
     * <p>Configuration needs exactly this one knob and nothing else; reaching the command runner or the
     * launcher from outside the module would expose the internals this class exists to hide.
     */
    public SystemdProcessSupervisor(String serviceDependency) {
        this(systemCommands(), systemLauncher(), serviceDependency, DEFAULT_STOP_BUDGET, new CgroupGroupReader(),
            systemCommands(ENTRY_QUERY_TIMEOUT));
    }

    /**
     * @param serviceDependency unit this run is {@code BindsTo}, or {@code null}/blank for none.
     *     A {@code BindsTo} naming a unit that does not exist in the same manager makes every launch
     *     fail at submit time ("Unit … not found"), which is why this is injectable: while the console is
     *     still a system unit (before T4.2 makes it a user unit) a user-level run has nothing to bind to.
     */
    public SystemdProcessSupervisor(CommandRunner commands, Launcher launcher, String serviceDependency) {
        this(commands, launcher, serviceDependency, DEFAULT_STOP_BUDGET);
    }

    /**
     * @param foreignStopBudget how long a stop may spend on a unit this JVM did not launch. A run launched
     *     here carries its own {@link LaunchSpec#stopTimeout()}; a unit left by a previous process has no
     *     spec to ask, so the deployment decides once. Ten seconds matches what both providers ask for a
     *     live run.
     */
    public SystemdProcessSupervisor(CommandRunner commands, Launcher launcher, String serviceDependency,
                                    Duration foreignStopBudget) {
        this(commands, launcher, serviceDependency, foreignStopBudget, new CgroupGroupReader());
    }

    /**
     * Test seam only: the cgroup root is a filesystem fact, so a fake tree replaces the host's. Nothing above
     * this layer may choose it — a supervisor that reads a different cgroup than the kernel's would confirm
     * stops it never proved.
     */
    SystemdProcessSupervisor(CommandRunner commands, Launcher launcher, String serviceDependency,
                             Duration foreignStopBudget, CgroupGroupReader groups) {
        this(commands, launcher, serviceDependency, foreignStopBudget, groups, commands);
    }

    private SystemdProcessSupervisor(CommandRunner commands, Launcher launcher, String serviceDependency,
                                     Duration foreignStopBudget, CgroupGroupReader groups, CommandRunner entryCommands) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.entryCommands = Objects.requireNonNull(entryCommands, "entryCommands");
        this.launcher = Objects.requireNonNull(launcher, "launcher");
        this.serviceDependency = serviceDependency == null ? "" : serviceDependency.trim();
        this.foreignStopBudget = Objects.requireNonNull(foreignStopBudget, "foreignStopBudget");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    @Override
    public RunHandle launch(String runId, LaunchSpec spec) { return prepareLaunch(runId, spec).get(); }

    @Override
    public java.util.function.Supplier<RunHandle> prepareLaunch(String runId, LaunchSpec spec) {
        String unitName = ProcessSupervisor.unitName(runId);
        Objects.requireNonNull(spec, "spec");
        var handle = new RunHandle(runId, unitName, Instant.now(), null);
        var run = new Supervised(spec, handle);
        if (supervised.putIfAbsent(runId, run) != null)
            throw new IllegalStateException("Run is already supervised: " + runId);
        var invoked = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (!invoked.compareAndSet(false, true))
                throw new IllegalStateException("Launch invocation already used");
            try {
                LaunchEntry candidate = LaunchEntry.capture(spec.executable()).orElse(null);
                var activation = candidate == null ? null : SystemdLaunchEntry.Activation.reserve(spec.environment());
                String description = activation == null ? null : "AgentsMaster accepted entry " + UUID.randomUUID();
                synchronized (run) {
                    run.entryCandidate = activation == null ? null : candidate;
                    run.entryDescription = description;
                    run.entryActivation = activation;
                }
                Process process = Objects.requireNonNull(launcher.start(assemble(runId, spec, serviceDependency, description, activation)));
                synchronized (run) {
                    run.launcher = process;
                    run.drainProcess = new OutputDrainProcess(process);
                    run.launchState = LaunchState.ACCEPTED;
                }
            } catch (LaunchRefusedException refused) {
                supervised.remove(runId, run);
                if (run.entryActivation != null) run.entryActivation.retire();
                throw refused;
            } catch (RuntimeException | Error failure) {
                synchronized (run) { run.launchState = LaunchState.UNRESOLVED_FAILURE; }
                throw failure;
            }
            return handle;
        };
    }

    /**
     * Stops the run's unit, whether or not this JVM launched it.
     *
     * <p>The address is the persisted unit name (design §3.4): a run left running by a previous process
     * has no entry in this JVM's map, and refusing it there would be exactly the leak that makes a
     * restart unsafe. A unit that is not there at all is stopped; a unit whose state cannot be read is
     * not, because a failed query is not evidence of absence. Only two facts release the stop: systemd's
     * structured {@code LoadState=not-found}, or a unit that has settled <em>and</em> whose cgroup is
     * recursively empty.
     *
     * <p>A stop command that cannot finish inside the budget — what a group ignoring SIGTERM produces —
     * decides nothing on its own: the job is queued without blocking, the escalation still runs, and the
     * verdict still comes from the unit state and its cgroup rather than from the command's exit.
     */
    @Override
    public StopOutcome stop(String runId) { return stopOwned(runId, false); }

    @Override
    public StopOutcome stopForOutputDrain(String runId) { return stopOwned(runId, true); }

    private StopOutcome stopOwned(String runId, boolean preserveOutput) {
        var run = supervised.get(runId);
        String unit = ProcessSupervisor.unitName(runId);
        if (run != null) synchronized (run) {
            run.entryClosing = true;
            if (run.entryReaders != 0) run.entryInvalid = true;
            if (preserveOutput && run.drainOwnership != DrainOwnership.ENDED)
                run.drainOwnership = DrainOwnership.READING;
            if (run.launchState != LaunchState.ACCEPTED)
                return StopOutcome.unconfirmed("launch invocation still pending or unresolved");
        }
        Duration budget = run == null ? foreignStopBudget : run.spec.stopTimeout();
        Duration confirmation = confirmWindow(budget);
        long deadline = System.nanoTime() + budget.plus(confirmation).toNanos();
        String stopFailure = attempt(List.of(CONTROL, "--user", "stop", "--no-block", unit));
        GroupVerdict verdict = awaitGone(unit, within(deadline, budget));
        if (!verdict.gone()) {
            attempt(List.of(CONTROL, "--user", "kill", "--signal=SIGKILL", unit));
            verdict = awaitGone(unit, within(deadline, confirmation));
        }
        if (!verdict.gone())
            return StopOutcome.unconfirmed("unit " + unit + " still " + verdict.detail()
                + (stopFailure == null ? "" : " (stop command failed: " + stopFailure + ")"));
        if (run != null) {
            // A live systemd-run client could still create a unit after a temporary not-found.
            // Settle that same launcher without closing stdout/stderr read ends, then stop/read
            // the unit again AFTER no invocation/client from this owner can create it.
            boolean preserveLauncherOutput;
            synchronized (run) { preserveLauncherOutput = preserveOutput || run.drainOwnership == DrainOwnership.READING; }
            if (!settleLauncher(run, within(deadline, confirmation), preserveLauncherOutput))
                return StopOutcome.unconfirmed("owned launcher has not terminated");
            attempt(List.of(CONTROL, "--user", "stop", "--no-block", unit));
            verdict = awaitGone(unit, within(deadline, confirmation));
            if (!verdict.gone())
                return StopOutcome.unconfirmed("unit remains unproven after launcher termination");
            boolean held;
            synchronized (run) { run.groupStopConfirmed = true; held = run.drainOwnership == DrainOwnership.READING; }
            if (preserveOutput && run.drainOwnership != DrainOwnership.ENDED) return StopOutcome.stopped(StopOutcome.Method.SYSTEMD_STOP);
            if (held) return StopOutcome.unconfirmed("output drain still owned by its caller");
            if (finishOutputDrain(runId, within(deadline, confirmation)) != OutputFinalization.COMPLETED)
                return StopOutcome.unconfirmed("launcher stream cleanup has not completed");
        }
        return StopOutcome.stopped(StopOutcome.Method.SYSTEMD_STOP);
    }

    private static Duration within(long deadline, Duration maximum) {
        return Duration.ofNanos(Math.max(0, Math.min(maximum.toNanos(), deadline - System.nanoTime())));
    }

    @Override
    public OutputFinalization finishOutputDrain(String runId, Duration budget) {
        Objects.requireNonNull(budget);
        if (budget.isNegative()) throw new IllegalArgumentException("Negative finalization budget");
        var run = supervised.get(runId);
        if (run == null) return OutputFinalization.NOT_REQUIRED;
        java.util.concurrent.CompletableFuture<Boolean> finished;
        synchronized (run) {
            run.drainOwnership = DrainOwnership.ENDED; // relinquish the caller's read ownership, not supervision
            if (run.streamsClosed) return OutputFinalization.COMPLETED;
            if (run.launchState != LaunchState.ACCEPTED || !run.groupStopConfirmed
                    || run.launcher == null || run.launcher.isAlive())
                return OutputFinalization.UNKNOWN;
            if (!run.finalizing) {
                // One owned IO closer per invocation; a timeout retains this exact worker/future.
                // A later stop-only call may retry a completed failure, never duplicate a pending one.
                run.finalizing = true;
                finished = new java.util.concurrent.CompletableFuture<>();
                run.finalization = finished;
                Process process = run.launcher;
                var completion = finished;
                Thread worker = Thread.ofVirtual().name("systemd-owned-pipe-finalizer").unstarted(() -> {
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
        } catch (java.util.concurrent.TimeoutException | ExecutionException unknown) {
            // Do not cancel the IO closer or pretend that a cancelled Future closed the pipes.
            return OutputFinalization.UNKNOWN;
        }
    }

    /**
     * Runs one control command and reports why it failed instead of throwing.
     *
     * <p>A stop's answer is a verdict about the group, not an exception: a {@code systemctl} that times out
     * or cannot reach the bus is evidence that the stop is unproven, and the caller still needs the
     * escalation to run. Turning that failure into a thrown exception would abandon the group alive with
     * no verdict recorded — the one outcome this class exists to prevent.
     */
    private String attempt(List<String> argv) {
        try {
            commands.run(argv);
            return null;
        } catch (RuntimeException failure) {
            String message = failure.getMessage();
            return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
        }
    }

    /** Release only after the original invocation, group stop and owned IO finalization are proven complete. */
    @Override
    public void release(String runId) {
        var run = supervised.get(runId);
        if (run == null) return;
        synchronized (run) {
            if (run.launchState != LaunchState.ACCEPTED || !run.groupStopConfirmed || !run.streamsClosed
                    || run.drainOwnership == DrainOwnership.READING || run.finalizing || run.launcher == null || run.launcher.isAlive())
                throw new IllegalStateException("Systemd supervision is not ready for release");
            supervised.remove(runId, run);
        }
        if (run.entryActivation != null) run.entryActivation.retire();
    }

    @Override
    public EndFacts endFacts(String runId) {
        var run = supervised.get(runId);
        if (run == null || run.launchState != LaunchState.ACCEPTED) return EndFacts.unknown();
        var result = commands.run(show(run.handle.unitName(),
            "ActiveState", "LoadState", "ControlGroup", "ExecMainStatus", "ExecMainCode"));
        var verdict = verdict(result);
        var values = properties(result);
        boolean settled = verdict.gone();
        // ExecMainStatus is a signal number when ExecMainCode=killed; naming that signal is T4.5's
        // semantic switch, so this card reports only the exit code it can state without guessing.
        Integer exitCode = settled && "exited".equals(values.get("ExecMainCode"))
            ? number(values.get("ExecMainStatus")) : null;
        return new EndFacts(exitCode, null, null, null, run.handle.startedAt(), settled ? Instant.now() : null);
    }

    @Override
    public Optional<LaunchEntry> startedEntry(String runId) {
        if (runId == null) return Optional.empty();
        var run = supervised.get(runId);
        if (run == null) return Optional.empty();
        LaunchEntry candidate;
        Process client;
        String description;
        boolean closing;
        synchronized (run) {
            if (run.entryInvalid || run.launchState != LaunchState.ACCEPTED || run.entryCandidate == null)
                return Optional.empty();
            candidate = run.entryCandidate;
            client = run.launcher;
            description = run.entryDescription;
            closing = run.entryClosing;
            if (closing) {
                if (!run.groupStopConfirmed || run.observedEntry == null || client.isAlive()) return Optional.empty();
            } else {
                run.entryReaders++;
            }
        }
        if (closing) {
            // The consumer asks again after stop, when the task and even the unit may be gone.
            // Only prior live proof is eligible for this file revalidation.
            boolean unchanged = Boolean.TRUE.equals(boundedEntryRead(candidate::unchanged));
            synchronized (run) {
                if (supervised.get(runId) != run || run.entryInvalid) return Optional.empty();
                if (!unchanged) run.entryInvalid = true;
                return unchanged ? Optional.of(candidate) : Optional.empty();
            }
        }
        return observeEntry(runId, run, candidate, client, description);
    }

    private Optional<LaunchEntry> observeEntry(String runId, Supervised run, LaunchEntry candidate,
                                                Process client, String description) {
        EntrySample sample = null;
        boolean accepted = false;
        try {
            sample = boundedEntryRead(() -> sampleEntry(run.handle.unitName() + ".service", candidate, client,
                description, run.entryActivation));
        } finally {
            synchronized (run) {
                run.entryReaders--;
                if (!run.entryClosing && !run.entryInvalid && supervised.get(runId) == run) {
                    var observed = sample == null ? null : sample.observation();
                    if (sample == null || sample.conflict()
                        || (run.observedEntry != null && !run.observedEntry.equals(observed))) {
                        run.entryInvalid = true;
                    } else if (observed != null && client.isAlive()) {
                        run.observedEntry = observed;
                        accepted = true;
                    }
                }
            }
        }
        return accepted ? Optional.of(candidate) : Optional.empty();
    }

    private EntrySample sampleEntry(String unit, LaunchEntry candidate, Process client, String description,
                                    SystemdLaunchEntry.Activation activation) throws IOException, InterruptedException {
        if (!client.isAlive() || !candidate.unchanged()) return new EntrySample(null, true);
        var before = awaitEntryUnit(unit, description, client);
        if (before == null) return new EntrySample(null, false);
        // An active unit is eligible only for the activation that reserved the one-shot
        // start-pre proof. The first successful show must never select the activation.
        if (!before.invocation().equals(activation.invocation())) return new EntrySample(null, true);
        var observed = SystemdLaunchEntry.observe(before, candidate, () -> entryUnit(unit, description, client.pid()));
        if (observed == null || !before.invocation().equals(activation.invocation())) return new EntrySample(null, true);
        return new EntrySample(observed, false);
    }

    private record EntrySample(SystemdLaunchEntry.Observation observation, boolean conflict) { }

    private static <T> T boundedEntryRead(Callable<T> read) {
        // A stuck observation can outlive cancellation, but only this caller can publish the
        // result, under the same run's ownership lock and inside the lookup budget.
        var task = new FutureTask<>(read);
        try {
            Thread.ofVirtual().name("systemd-entry-observer").start(task);
            return task.get(ENTRY_LOOKUP_BUDGET.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException | RuntimeException unavailable) {
            // Incomplete manager or file observations are not evidence.
        } finally {
            task.cancel(true);
        }
        return null;
    }

    private SystemdLaunchEntry.Unit awaitEntryUnit(String unit, String description, Process client)
            throws InterruptedException {
        long deadline = System.nanoTime() + ENTRY_STARTUP_WINDOW.toNanos();
        do {
            var state = entryProperties(unit);
            var identity = SystemdLaunchEntry.Unit.read(state, unit, description, client.pid());
            if (identity != null) return identity;
            // The client is asynchronous. Only the startup window for this exact attempt may
            // wait, never a different invocation or an already-running but invalid identity.
            if (!"not-found".equals(state.get("LoadState"))
                && !(description.equals(state.get("Description"))
                     && Set.of("activating", "inactive").contains(state.getOrDefault("ActiveState", ""))))
                return null;
            if (!client.isAlive() || System.nanoTime() >= deadline) return null;
            Thread.sleep(POLL.toMillis());
        } while (System.nanoTime() < deadline);
        return null;
    }

    private SystemdLaunchEntry.Unit entryUnit(String unit, String description, long clientPid) {
        return SystemdLaunchEntry.Unit.read(entryProperties(unit), unit, description, clientPid);
    }

    private Map<String, String> entryProperties(String unit) {
        var result = entryCommands.run(show(unit, "Id", "Description", "LoadState", "Transient", "Type", "Restart",
            "ActiveState", "SubState", "InvocationID", "MainPID", "ExecMainPID", "ExecMainStartTimestampMonotonic",
            "ControlGroup", "StartLimitIntervalUSec", "StartLimitBurst"));
        var values = properties(result);
        return result.exitCode() == 0 || (result.exitCode() == 4 && "not-found".equals(values.get("LoadState")))
            ? values : Map.of();
    }

    /**
     * Pipes of a supervised run: the launcher's own streams, which systemd forwards to the unit because
     * the launch used {@code --pipe}. Same contract as the local supervisor, so the protocol layer does
     * not know which one it is talking to.
     */
    public RuntimeIo io(String runId) {
        var run = supervised.get(runId);
        if (run == null || run.launcher == null) throw new IllegalArgumentException("Run is not supervised: " + runId);
        var process = run.launcher;
        return new RuntimeIo() {
            @Override public OutputStream stdin() { return process.getOutputStream(); }
            @Override public InputStream stdout() { return process.getInputStream(); }
            @Override public InputStream stderr() { return process.getErrorStream(); }
            // --pipe forwards the unit's stdout straight to this pipe: there is no host attachment or
            // teardown step that could have dropped a byte, so this side can certify the stream.
            @Override public boolean outputUntruncated() { return true; }
        };
    }

    /**
     * The {@code systemd-run} argv for a run: the fixed unit properties first, then the spec's own cwd and
     * environment, then the command. Exposed so the exact argument list is testable without a systemd bus.
     */
    public static List<String> assemble(String runId, LaunchSpec spec) {
        return assemble(runId, spec, SERVICE_DEPENDENCY);
    }

    /** The same argv with an explicit binding target; a blank target omits the {@code BindsTo} property. */
    public static List<String> assemble(String runId, LaunchSpec spec, String serviceDependency) {
        return assemble(runId, spec, serviceDependency, null, null);
    }

    private static List<String> assemble(String runId, LaunchSpec spec, String serviceDependency, String description,
                                         SystemdLaunchEntry.Activation activation) {
        Objects.requireNonNull(spec, "spec");
        var argv = new ArrayList<>(List.of(
            LAUNCH, "--user", "--pipe", "--unit=" + ProcessSupervisor.unitName(runId),
            "-p", "Type=exec",
            "-p", "Restart=no",
            "-p", "KillMode=control-group"));
        if (activation != null) {
            argv.add("--description=" + description);
            // A failed first activation may never reach ExecStartPre. The user manager
            // consumes its only start permit before that hook can run.
            argv.addAll(List.of("-p", "StartLimitIntervalSec=infinity", "-p", "StartLimitBurst=1",
                "-p", activation.startPre()));
        }
        if (serviceDependency != null && !serviceDependency.isBlank())
            argv.addAll(List.of("-p", "BindsTo=" + serviceDependency.trim()));
        argv.addAll(List.of("-p", "WorkingDirectory=" + spec.workingDirectory()));
        // Sorted so the argv is reproducible; an environment map has no meaningful order.
        spec.environment().entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> argv.add("--setenv=" + entry.getKey() + "=" + entry.getValue()));
        argv.add("--");
        argv.add(spec.executable());
        argv.addAll(spec.arguments());
        return List.copyOf(argv);
    }

    /**
     * Settle the original client before final absence is accepted. Never close stdout/stderr
     * read ends here: a dead child may still have unread final frames in those pipes.
     */
    private static boolean settleLauncher(Supervised run, Duration window, boolean preserveOutput) {
        Process process;
        synchronized (run) {
            if (run.launchState != LaunchState.ACCEPTED || run.launcher == null) return false;
            process = run.launcher;
        }
        try { process.getOutputStream().close(); } catch (IOException ignored) { }
        long deadline = System.nanoTime() + window.toNanos();
        try {
            long grace = Math.max(0, window.toMillis() / 2);
            if (process.isAlive() && !process.waitFor(grace, TimeUnit.MILLISECONDS)) {
                if (preserveOutput) run.drainProcess.signal(true);
                else process.destroyForcibly(); // ordinary stop retains its existing policy
            }
            long remaining = Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            if (process.isAlive()) process.waitFor(remaining, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (preserveOutput) run.drainProcess.signal(true);
            else process.destroyForcibly();
        }
        return !process.isAlive();
    }

    private GroupVerdict awaitGone(String unit, Duration window) {
        long deadline = System.nanoTime() + window.toNanos();
        GroupVerdict current = verdict(unit);
        while (!current.gone() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(POLL.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            current = verdict(unit);
        }
        return current;
    }

    /**
     * The unit is only half the address; its cgroup is the other half. {@code ActiveState=inactive} says
     * systemd stopped tracking the unit, not that the kernel has no process left under it — a
     * {@code BindsTo} dependency that died leaves exactly that shape. So presence is answered by the same
     * judgement {@link #stop} waits for, and doubt is answered with {@code EMPTY}.
     */
    @Override
    public java.util.Optional<Boolean> present(String runId) {
        var run = supervised.get(runId);
        if (run != null && run.launchState != LaunchState.ACCEPTED) return java.util.Optional.empty();
        GroupVerdict verdict = verdict(ProcessSupervisor.unitName(runId));
        return switch (verdict.state()) {
            case LIVE -> java.util.Optional.of(true);
            case ABSENT, EMPTY -> java.util.Optional.of(false);
            case UNKNOWN -> java.util.Optional.empty();
        };
    }

    /**
     * One {@code systemctl show} read, resolved against the cgroup.
     *
     * <p>{@code LoadState=not-found} is systemd's own structured "this unit does not exist" (it answers
     * that with exit 4), which is the one absence a failed exit still carries. A readable state is then
     * combined with the unit's cgroup: any pid in that subtree means the group is live whatever the state
     * calls itself, and an unreadable subtree proves nothing. A successful query that reports no
     * {@code ControlGroup} at all describes a unit with no group left to inspect, which is empty, not
     * unknown.
     */
    private GroupVerdict verdict(String unit) {
        return verdict(commands.run(show(unit, "ActiveState", "LoadState", "ControlGroup")));
    }

    private GroupVerdict verdict(CommandResult result) {
        var values = properties(result);
        if ("not-found".equals(values.get("LoadState")))
            return new GroupVerdict(GroupState.ABSENT, "not found");
        if (result.exitCode() != 0)
            return new GroupVerdict(GroupState.UNKNOWN, "unreadable (systemctl exit " + result.exitCode() + ")");
        String active = values.getOrDefault("ActiveState", "unknown");
        String controlGroup = values.getOrDefault("ControlGroup", "");
        GroupState group = controlGroup.isBlank() ? GroupState.EMPTY : groups.state(controlGroup);
        if (group == GroupState.LIVE)
            return new GroupVerdict(GroupState.LIVE, "ActiveState=" + active + " with a live cgroup");
        if (group == GroupState.UNKNOWN)
            return new GroupVerdict(GroupState.UNKNOWN, "unreadable (cgroup " + controlGroup + ")");
        if (SETTLED.contains(active))
            return new GroupVerdict(GroupState.EMPTY, "ActiveState=" + active + " with an empty cgroup");
        // A unit that still claims to run is not an absence, even before its cgroup has a member.
        return new GroupVerdict(GroupState.LIVE, "ActiveState=" + active);
    }

    /**
     * What one look at the unit and its cgroup proved.
     *
     * @param state the same four-state vocabulary the local supervisor and the startup sweep use
     * @param detail what a log line or an unconfirmed reason may say about it
     */
    private record GroupVerdict(GroupState state, String detail) {
        boolean gone() { return state.confirmedGone(); }
    }

    private static List<String> show(String unit, String... properties) {
        var argv = new ArrayList<String>(List.of(CONTROL, "--user", "show"));
        for (String property : properties) {
            argv.add("-p");
            argv.add(property);
        }
        argv.add(unit);
        return List.copyOf(argv);
    }

    private static Map<String, String> properties(CommandResult result) {
        var values = new HashMap<String, String>();
        for (String line : result.stdout().split("\\R")) {
            int equals = line.indexOf('=');
            if (equals > 0) values.put(line.substring(0, equals), line.substring(equals + 1).trim());
        }
        return values;
    }

    private static Integer number(String value) {
        if (value == null) return null;
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    private static Duration confirmWindow(Duration stopTimeout) {
        if (stopTimeout.compareTo(MIN_CONFIRM_WINDOW) < 0) return MIN_CONFIRM_WINDOW;
        return stopTimeout.compareTo(MAX_CONFIRM_WINDOW) > 0 ? MAX_CONFIRM_WINDOW : stopTimeout;
    }

    /** Seam for tests: the real runner shells out, tests assert on the argv and fake the answers. */
    @FunctionalInterface
    public interface CommandRunner {
        CommandResult run(List<String> argv);
    }

    /** Seam for tests: the real launcher starts {@code systemd-run}, a fake can start a local fixture. */
    @FunctionalInterface
    public interface Launcher {
        Process start(List<String> argv);
    }

    public record CommandResult(int exitCode, String stdout, String stderr) {
        public CommandResult {
            if (stdout == null) stdout = "";
            if (stderr == null) stderr = "";
        }
    }

    /** Real runner for the short {@code systemctl} calls: bounded output, bounded wait, no shell. */
    static CommandRunner systemCommands() {
        return systemCommands(COMMAND_TIMEOUT);
    }

    private static CommandRunner systemCommands(Duration timeout) {
        return argv -> {
            try {
                var process = new ProcessBuilder(argv).redirectErrorStream(false).start();
                process.getOutputStream().close();
                try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                    var stdout = workers.submit(() -> process.getInputStream().readNBytes(MAX_OUTPUT_BYTES));
                    var stderr = workers.submit(() -> process.getErrorStream().readNBytes(MAX_OUTPUT_BYTES));
                    try {
                        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS))
                            throw new IllegalStateException("systemd command timed out: " + argv.get(0));
                        return new CommandResult(process.exitValue(),
                            new String(stdout.get(), StandardCharsets.UTF_8),
                            new String(stderr.get(), StandardCharsets.UTF_8));
                    } finally {
                        // Especially on observation cancellation, terminate the owned control
                        // process before the executor waits for its pipe readers.
                        if (process.isAlive()) process.destroyForcibly();
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot run " + argv.get(0), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted systemd command", e);
            } catch (ExecutionException e) {
                throw new IllegalStateException("Cannot read systemd output", e);
            }
        };
    }

    /** Real launcher: starts {@code systemd-run} and returns immediately; the pipes carry the run. */
    static Launcher systemLauncher() {
        return argv -> {
            try {
                return new ProcessBuilder(argv).redirectErrorStream(false).start();
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot launch " + argv.get(0), e);
            }
        };
    }

    private enum DrainOwnership { NOT_REQUESTED, READING, ENDED }

    private enum LaunchState { STARTING, ACCEPTED, UNRESOLVED_FAILURE }

    private static final class Supervised {
        final LaunchSpec spec;
        final RunHandle handle;
        volatile Process launcher;
        volatile OutputDrainProcess drainProcess;
        volatile LaunchState launchState = LaunchState.STARTING;
        volatile DrainOwnership drainOwnership = DrainOwnership.NOT_REQUESTED;
        LaunchEntry entryCandidate;
        String entryDescription;
        SystemdLaunchEntry.Activation entryActivation;
        SystemdLaunchEntry.Observation observedEntry;
        int entryReaders;
        boolean entryClosing, entryInvalid;
        boolean groupStopConfirmed, streamsClosed, finalizing;
        java.util.concurrent.CompletableFuture<Boolean> finalization;

        Supervised(LaunchSpec spec, RunHandle handle) {
            this.spec = spec;
            this.handle = handle;
        }
    }
}
