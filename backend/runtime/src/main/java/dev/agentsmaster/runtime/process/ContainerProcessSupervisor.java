package dev.agentsmaster.runtime.process;

import dev.agentsmaster.persistence.container.ContainerExecutionGate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import dev.agentsmaster.persistence.container.ContainerProofCodec;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Container execution ledger plus authenticated per-run Linux subreaper. */
public final class ContainerProcessSupervisor implements ProcessSupervisor {
    private static final java.nio.file.attribute.FileAttribute<?> PRIVATE =
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
    private final ContainerExecutionGate gate;
    private final LocalBinding local;
    private final Path helperExecutable, helperScript, stateRoot, socketRoot;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    public ContainerProcessSupervisor(ContainerExecutionGate gate, ContainerExecutionGate.LocalBinding local,
                                      Path helperExecutable, Path helperScript,
                                      Path executionStateRoot, Path socketRoot) {
        this.gate = Objects.requireNonNull(gate);
        this.local = Objects.requireNonNull(local);
        this.helperExecutable = Objects.requireNonNull(helperExecutable);
        this.helperScript = Objects.requireNonNull(helperScript);
        this.stateRoot = Objects.requireNonNull(executionStateRoot);
        this.socketRoot = Objects.requireNonNull(socketRoot);
    }

    @Override public RunHandle launch(String runId, LaunchSpec spec) {
        ProcessSupervisor.unitName(runId);
        Objects.requireNonNull(spec);
        // Reserve the identity before ANY refusal path: concurrent/repeated launch of a live ID
        // cannot masquerade as "never submitted" merely because admission/configuration changed.
        Run run = new Run(spec);
        if (runs.putIfAbsent(runId, run) != null) throw new IllegalStateException("Run already supervised");
        synchronized (run) {
            if (run.closed) throw refused(LaunchRefusedException.Reason.ADMISSION_BLOCKED, "Container launch already closed by stop");
            Kind kind;
            Map<String, Object> launch;
            String hash;
            Optional<LaunchEntry> entry;
            try {
                kind = kind(runId);
                validateConfiguration();
                launch = launchInput(spec);
                hash = ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput(spec.executable(), spec.arguments(),
                    spec.workingDirectory().normalize().toString(), spec.environment()));
                // Observe only the original absolute argv entry; never resolve or rewrite a token.
                entry = LaunchEntry.capture(spec.executable());
            } catch (IOException | IllegalArgumentException | UnsupportedOperationException invalid) {
                runs.remove(runId, run);
                throw refused(LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION, "Invalid container launch configuration", invalid);
            }
            // This observation is only an early denial. prepareLaunch owns the authoritative TX/CAS.
            if (!gate.admission(local).allowed()) {
                runs.remove(runId, run);
                throw refused(LaunchRefusedException.Reason.ADMISSION_BLOCKED, "Container execution admission is blocked");
            }
            // Any exception after this call may follow a committed UNCERTAIN intent. Never a refusal.
            run.intent = gate.prepareLaunch(local, runId, kind, hash);
            try {
                String unique = UUID.randomUUID().toString().replace("-", "");
                Path state = Files.createDirectory(stateRoot.resolve(unique), PRIVATE);
                Path socketDirectory = Files.createDirectory(socketRoot.resolve(unique), PRIVATE);
                run.state = state; run.socketDirectory = socketDirectory;
                Path socket = socketDirectory.resolve("control.sock");
                Map<String, Object> binding = binding(run.intent);
                run.session = new ContainerHelperProtocol.Session(socket, binding, ContainerHelperProtocol.randomToken());
                var builder = new ProcessBuilder(helperExecutable.toString(), "-I", helperScript.toString(),
                    "--state-dir", state.toString(), "--socket-dir", socketDirectory.toString(), "--binding",
                    new String(ContainerHelperProtocol.canonical(binding), StandardCharsets.US_ASCII));
                // Workload argv/env is bootstrap-only. Do not install workload overrides in this builder.
                run.process = builder.redirectErrorStream(false).start();
                run.handle = new RunHandle(runId, ProcessSupervisor.unitName(runId), Instant.now(), run.process.pid());
                // The map and Process are retained before waiting for readiness/bootstrap acknowledgement.
                awaitSocket(run, socket);
                run.result = run.session.request("bootstrap", launch, 0);
                run.rootPid = pid(run.result.payload().get("root_pid"));
                // A confirmed tree with no root means the helper refused to spawn: the run never started.
                if (run.result.confirmed() && run.rootPid == null)
                    throw new IOException("container helper could not spawn the workload");
                gate.recordRunning(run.intent);
                // The authenticated workload reply, not the helper PID, establishes acceptance.
                // Publish only after the normal launch path succeeds; failed submissions stay unknown.
                if (run.rootPid != null && run.result.observed("root_started_at_ms") != null
                    && ("RUNNING".equals(run.result.payload().get("state"))
                        || "CONFIRMED".equals(run.result.payload().get("state")))) {
                    run.entry = entry.filter(LaunchEntry::unchanged);
                }
                return run.handle;
            } catch (IOException problem) {
                throw new java.io.UncheckedIOException("Container helper submission or acknowledgement failed", problem);
            }
        }
    }

    /** Accepted entry metadata, retained after exit until release; not interpreter or stop evidence. */
    @Override public Optional<LaunchEntry> startedEntry(String runId) {
        var run = runs.get(runId);
        if (run == null) return Optional.empty();
        var observed = run.entry.filter(LaunchEntry::unchanged);
        return runs.get(runId) == run ? observed : Optional.empty();
    }

    @Override public StopOutcome stop(String runId) {
        ProcessSupervisor.unitName(runId);
        var run = runs.get(runId);
        if (run == null) return durableStopOrNeverSubmitted(runId);
        synchronized (run) {
            run.closed = true;
            try {
                var fact = durable(runId);
                if (fact.isPresent()) return StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);
                if (run.intent == null || run.process == null || run.session == null)
                    return durableStopOrNeverSubmitted(runId);
                // A previously authenticated ECHILD result is irreversible: the bootstrap path is closed.
                // Retain it across PG failure/frozen maintenance; it can be retried without respawning.
                if (run.result == null || !run.result.confirmed()) {
                    if (!run.process.isAlive()) return StopOutcome.unconfirmed("container helper is unavailable");
                    run.result = run.session.request("stop", null, (int)run.spec.stopTimeout().toMillis());
                }
                if (!run.result.confirmed()) return StopOutcome.unconfirmed("container helper could not confirm whole-tree stop");
                commitStop(run);
                return StopOutcome.stopped(StopOutcome.Method.valueOf((String)run.result.payload().get("method")));
            } catch (IOException | RuntimeException unknown) {
                return StopOutcome.unconfirmed("container stop proof is unavailable or not durably recorded");
            }
        }
    }

    @Override public Optional<Boolean> present(String runId) {
        ProcessSupervisor.unitName(runId);
        var run = runs.get(runId);
        try {
            if (durable(runId).isPresent()) return Optional.of(false);
            if (run == null) return Optional.empty();
            synchronized (run) {
                if (run.result != null && run.result.confirmed()) {
                    commitStop(run);
                    return Optional.of(false);
                }
                if (run.process == null || !run.process.isAlive() || run.session == null) return Optional.empty();
                run.result = run.session.request("status", null, 0);
                if (run.result.confirmed()) {
                    commitStop(run);
                    return Optional.of(false);
                }
                return "RUNNING".equals(run.result.payload().get("state")) ? Optional.of(true) : Optional.empty();
            }
        } catch (IOException | RuntimeException unknown) { return Optional.empty(); }
    }

    @Override public EndFacts endFacts(String runId) {
        var run = runs.get(runId);
        if (run == null) return EndFacts.unknown();
        synchronized (run) {
            if (run.result == null) return new EndFacts(null, null, null, null, null, null);
            return new EndFacts(run.result.exitCode(), null, null, null,
                run.result.observed("root_started_at_ms"), run.result.observed("root_ended_at_ms"));
        }
    }

    @Override public RuntimeIo io(String runId) {
        var run = runs.get(runId);
        if (run == null || run.process == null) throw new IllegalArgumentException("Run pipes unavailable");
        Process process = run.process;
        return new RuntimeIo() {
            @Override public OutputStream stdin() { return process.getOutputStream(); }
            @Override public InputStream stdout() {
                return new WorkloadStdout(process.getInputStream(), () -> helperOnlyEnd(run, process));
            }
            @Override public InputStream stderr() { return process.getErrorStream(); }
        };
    }

    /**
     * The workload's stdout rather than the helper's.
     *
     * <p>The JVM owns this pipe through {@code Process}, and the JDK closes that stream when the helper
     * exits: whatever had been drained is handed over once and every later read reports an end, even
     * though the workload inherited the same write end and may still be running. Reporting that end
     * would tell the run pipeline that the native stream finished while the process tree is alive, so
     * the run would be settled without a stop proof and its capacity would never return. An end is
     * therefore believed only when the helper is still there to have ended it, or when the workload it
     * launched is provably gone.
     */
    static final class WorkloadStdout extends InputStream {
        /** How often a withheld end re-asks whether the workload is still there. */
        private static final long POLL_MILLIS = 250;

        private final InputStream pipe;
        private final java.util.function.BooleanSupplier workloadMayStillRun;
        private volatile boolean closed;

        WorkloadStdout(InputStream pipe, java.util.function.BooleanSupplier workloadMayStillRun) {
            this.pipe = Objects.requireNonNull(pipe, "pipe");
            this.workloadMayStillRun = Objects.requireNonNull(workloadMayStillRun, "workloadMayStillRun");
        }

        @Override public int read() throws IOException {
            int value = pipe.read();
            return value < 0 ? end() : value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = pipe.read(buffer, offset, length);
            return count < 0 ? end() : count;
        }

        @Override public int available() throws IOException { return pipe.available(); }

        @Override public void close() throws IOException {
            closed = true;
            pipe.close();
        }

        /**
         * Withholds an end the workload has not corroborated, and asks again instead of consuming it.
         * The wait ends when the workload is gone (the end is then real), when the stream is closed, or
         * when this thread is interrupted — a shutdown is not an observation about the child.
         */
        private int end() {
            while (!closed && workloadMayStillRun.getAsBoolean()) {
                try {
                    Thread.sleep(POLL_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return -1;
        }
    }

    /**
     * True when the pipe's end is the helper's alone: the process that owned the JVM's view of the pipe
     * exited, while the workload it launched is still running. Every other end — the helper alive, or
     * the workload's root gone — is an ending the stream is allowed to report.
     */
    private static boolean helperOnlyEnd(Run run, Process helper) {
        if (helper.isAlive()) return false;
        Long root = run.rootPid;
        return root != null && ProcessHandle.of(root).map(ProcessHandle::isAlive).orElse(false);
    }

    @Override public void release(String runId) {
        var run = runs.get(runId);
        if (run == null) return;
        synchronized (run) {
            try {
                if (durable(runId).isEmpty()) return;
                if (run.process != null && run.process.isAlive()) {
                    if (run.session == null || !run.session.request("release", null, 0).confirmed()) return;
                }
                if (run.process != null) {
                    close(run.process.getOutputStream());
                    close(run.process.getInputStream());
                    close(run.process.getErrorStream());
                }
                runs.remove(runId, run);
                // Per-run directories only ever belong to this run and the durable tombstone is already
                // present, so a released run must not leave an inode behind.
                remove(run.socketDirectory);
                remove(run.state);
            } catch (IOException | RuntimeException ignored) {
                // Retain the exact handle for retry. Release never removes the gate's durable tombstone.
            }
        }
    }

    private void commitStop(Run run) {
        byte[] evidence = run.result.evidence();
        var fact = new StopFact(StopBasis.HELPER_ECHILD, ContainerProofCodec.sha256(evidence), evidence,
            Instant.now(), run.result.exitCode());
        gate.recordStopped(run.intent, fact);
    }

    private Optional<Execution> durable(String runId) {
        return gate.find(runId).filter(execution -> execution.phase() == Phase.NEVER_SUBMITTED
            || execution.phase() == Phase.STOP_CONFIRMED && execution.stop() != null);
    }

    private StopOutcome durableStopOrNeverSubmitted(String runId) {
        try {
            if (durable(runId).isPresent() || gate.recordNeverSubmitted(local, runId))
                return StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);
        } catch (RuntimeException unknown) {
            return StopOutcome.unconfirmed("container execution state unavailable");
        }
        return StopOutcome.unconfirmed("no durable stop fact for container execution");
    }

    private void validateConfiguration() throws IOException {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).equals("linux"))
            throw new IOException("Linux required");
        if (!helperExecutable.isAbsolute() || !Files.isRegularFile(helperExecutable) || !Files.isExecutable(helperExecutable)
            || !helperScript.isAbsolute() || !Files.isRegularFile(helperScript, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("trusted absolute helper paths required");
        privateRoot(stateRoot);
        privateRoot(socketRoot);
        if (socketRoot.resolve("0".repeat(32)).resolve("control.sock").toString().getBytes(StandardCharsets.UTF_8).length > 103)
            throw new IOException("helper socket path too long");
    }

    private static void privateRoot(Path path) throws IOException {
        if (!path.isAbsolute() || !path.normalize().equals(path)) throw new IOException("absolute private root required");
        for (Path current = path; current != null; current = current.getParent())
            if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("private root contains symlink or nondirectory");
        int owner = (int) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS);
        int actual = (int) Files.getAttribute(Path.of("/proc/self"), "unix:uid");
        if (owner != actual || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("runtime root must be private and owned by the JVM user");
    }

    private static Map<String, Object> launchInput(LaunchSpec spec) {
        if (spec.arguments().size() > 4096 || spec.environment().size() > 4096) throw new IllegalArgumentException("launch count limit");
        validateString(spec.executable());
        validateString(spec.workingDirectory().normalize().toString());
        spec.arguments().forEach(ContainerProcessSupervisor::validateString);
        spec.environment().forEach((key, value) -> {
            validateString(key);
            validateString(value);
            if (key.isEmpty() || key.contains("=")) throw new IllegalArgumentException("invalid environment key");
        });
        Map<String, Object> launch = Map.of("executable", spec.executable(), "arguments", spec.arguments(),
            "working_directory", spec.workingDirectory().normalize().toString(), "environment", spec.environment());
        if (ContainerHelperProtocol.canonical(launch).length > ContainerHelperProtocol.MAX_FRAME - 16_384)
            throw new IllegalArgumentException("launch frame limit");
        return launch;
    }

    private static void validateString(String value) {
        if (value.indexOf('\0') >= 0 || value.getBytes(StandardCharsets.UTF_8).length > 65536)
            throw new IllegalArgumentException("invalid launch string");
        // canonical performs strict surrogate validation, before any intent or OS submission.
        ContainerHelperProtocol.canonical(value);
    }

    private Map<String, Object> binding(Intent intent) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("installation_id", local.installationId());
        fields.put("deployment_id", local.deploymentId());
        fields.put("storage_id", local.storageId());
        fields.put("restore_epoch", local.restoreEpoch());
        fields.put("incarnation", intent.incarnation());
        fields.put("intent_id", intent.intentId());
        fields.put("execution_id", intent.executionId());
        fields.put("registration_digest", intent.registrationDigest());
        fields.put("epoch", intent.epoch());
        fields.put("command_hash", intent.commandHash());
        return fields;
    }

    /** The workload root the helper reported, or null when it reported none. */
    private static Long pid(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static Kind kind(String runId) {
        String uuid = runId.startsWith("catalog-") ? runId.substring(8) : runId;
        if (!uuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw new IllegalArgumentException("container execution ID must be business UUID or catalog-UUID");
        return runId.startsWith("catalog-") ? Kind.CATALOG : Kind.BUSINESS;
    }

    private static void awaitSocket(Run run, Path socket) throws IOException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!Files.exists(socket, LinkOption.NOFOLLOW_LINKS)) {
            if (!run.process.isAlive()) throw new IOException("helper exited before bootstrap");
            if (System.nanoTime() >= deadline) throw new IOException("helper readiness timed out");
            try { Thread.sleep(10); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("helper readiness interrupted");
            }
        }
    }

    private static void close(java.io.Closeable stream) { try { stream.close(); } catch (IOException ignored) {} }
    /** Best effort: a leftover directory must never make a released run look unprovable again. */
    private static void remove(Path directory) {
        if (directory == null) return;
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }
    private static LaunchRefusedException refused(LaunchRefusedException.Reason reason, String message) {
        return new LaunchRefusedException(reason, message);
    }
    private static LaunchRefusedException refused(LaunchRefusedException.Reason reason, String message, Throwable cause) {
        return new LaunchRefusedException(reason, message, cause);
    }
    private static final class Run {
        final LaunchSpec spec;
        volatile Optional<LaunchEntry> entry = Optional.empty();
        Intent intent;
        volatile Process process;
        RunHandle handle;
        ContainerHelperProtocol.Session session;
        ContainerHelperProtocol.Result result;
        /** The workload the helper reported at bootstrap; the only positive sign it is still there. */
        volatile Long rootPid;
        Path state, socketDirectory;
        boolean closed;
        Run(LaunchSpec spec) { this.spec = spec; }
    }
}
