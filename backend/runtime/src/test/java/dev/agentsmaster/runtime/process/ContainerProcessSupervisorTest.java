package dev.agentsmaster.runtime.process;

import dev.agentsmaster.persistence.container.ContainerExecutionGate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ContainerProcessSupervisorTest {
    @TempDir Path temporary;
    private final java.util.ArrayList<Path> sockets = new java.util.ArrayList<>();
    private static final LocalBinding LOCAL = new LocalBinding("installation", "deployment", "storage", "restore", "incarnation");

    @Test void canonicalBootstrapPreservesUnicodeWithoutDependingOnLocale() {
        assertEquals("{\"a\":null,\"text\":\"\\u672a\\u77e5\\n\",\"z\":[true,17]}",
            new String(ContainerHelperProtocol.canonical(new java.util.LinkedHashMap<>() {{
                put("z", List.of(true, 17)); put("text", "未知\n"); put("a", null);
            }}), StandardCharsets.US_ASCII));
    }

    @Test void durableOldFactsAnswerAbsentWithoutAdoptingMissingSocket() {
        var gate = new MemoryGate();
        gate.executions.put("old", new Execution("old", Phase.STOP_CONFIRMED, null,
            new StopFact(StopBasis.HOST_CERTIFICATE, "a".repeat(64), new byte[]{1}, Instant.now(), null)));
        var supervisor = supervisor(gate);
        assertEquals(Optional.of(false), supervisor.present("old"));
        assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop("old"));
        assertEquals(Optional.empty(), supervisor.present("missing"));
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("missing"));
        assertNull(supervisor.endFacts("old").exitCode(), "host death proof does not invent root exit");
    }

    @Test void databaseQueryFailureCannotBecomeAbsence() {
        var gate = new MemoryGate();
        gate.failFind = true;
        var supervisor = supervisor(gate);
        assertEquals(Optional.empty(), supervisor.present("unknown"));
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop("unknown"));
    }

    @Test void invalidPlatformOrTrustedPathsRefuseBeforeAnyIntentOrSubmission() {
        var gate = new MemoryGate();
        var supervisor = supervisor(gate);
        var error = assertThrows(LaunchRefusedException.class, () -> supervisor.launch(UUID.randomUUID().toString(),
            new LaunchSpec("python3", List.of("-c", "pass"), temporary, Map.of(), Duration.ofSeconds(1))));
        assertEquals(LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION, error.reason());
        assertTrue(gate.executions.isEmpty());
    }

    @Test @EnabledOnOs(OS.LINUX)
    void admissionDenialRefusesBeforePrepareAndAmbiguousCommitNeverBecomesRefusal() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        gate.allowed = false;
        var denied = assertThrows(LaunchRefusedException.class, () -> supervisor.launch(id, spec("pass")));
        assertEquals(LaunchRefusedException.Reason.ADMISSION_BLOCKED, denied.reason());
        assertTrue(gate.executions.isEmpty());
        gate.allowed = true;
        gate.failPrepareAfterCommit = true;
        assertThrows(IllegalStateException.class, () -> supervisor.launch(id, spec("pass")));
        assertEquals(Phase.UNCERTAIN, gate.executions.get(id).phase());
        assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
        assertEquals(Optional.empty(), supervisor.present(id));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void postBootstrapDatabaseFailureKeepsAStoppableHandle() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        gate.failRunning = true;
        assertThrows(IllegalStateException.class, () -> supervisor.launch(id, spec("import time; time.sleep(30)")));
        try {
            assertEquals(Optional.of(true), supervisor.present(id));
            assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id));
            assertEquals(Optional.of(false), supervisor.present(id));
        } finally { supervisor.stop(id); supervisor.release(id); }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void repeatedLiveRunCannotBeMisreportedAsPreOsRefusalAfterAdmissionCloses() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        supervisor.launch(id, spec("import time; time.sleep(30)"));
        try {
            gate.allowed = false;
            assertThrows(IllegalStateException.class, () -> supervisor.launch(id, spec("pass")),
                "existing live execution makes a generic duplicate failure mandatory");
            assertEquals(Optional.of(true), supervisor.present(id));
        } finally { supervisor.stop(id); supervisor.release(id); }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void missingHelperWithLiveDescendantIsUnknownAndCannotBeReleased() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        var handle = supervisor.launch(id, spec("import os,time; os.write(1,(str(os.getpid())+'\\n').encode()); time.sleep(30)"));
        long child = Long.parseLong(new java.io.BufferedReader(new java.io.InputStreamReader(supervisor.io(id).stdout())).readLine());
        try {
            ProcessHandle.of(handle.pid()).orElseThrow().destroyForcibly();
            long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
            while (ProcessHandle.of(handle.pid()).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
            assertEquals(Optional.empty(), supervisor.present(id));
            assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
            supervisor.release(id);
            assertNotNull(supervisor.io(id), "unresolved helper failure must retain handle");
            assertEquals(Phase.RUNNING, gate.executions.get(id).phase());
        } finally { ProcessHandle.of(child).ifPresent(ProcessHandle::destroyForcibly); }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void binaryPipesCloseBeforeReleaseAndPgFailureRetainsAuthenticatedResult() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String id = "catalog-" + UUID.randomUUID();
        supervisor.launch(id, spec("import os,sys; d=sys.stdin.buffer.read(); os.write(1,d); os.write(2,b'\\x00\\xff')"));
        try {
            byte[] input = new byte[65536];
            for (int i = 0; i < input.length; i++) input[i] = (byte) i;
            var io = supervisor.io(id);
            var stdout = java.util.concurrent.CompletableFuture.supplyAsync(() -> read(io.stdout()));
            var stderr = java.util.concurrent.CompletableFuture.supplyAsync(() -> read(io.stderr()));
            io.stdin().write(input);
            io.stdin().close();
            assertArrayEquals(input, stdout.get(4, java.util.concurrent.TimeUnit.SECONDS));
            assertArrayEquals(new byte[]{0, (byte)255}, stderr.get(4, java.util.concurrent.TimeUnit.SECONDS));
            gate.failStop = true;
            assertInstanceOf(StopOutcome.Unconfirmed.class, supervisor.stop(id));
            assertEquals(Optional.empty(), supervisor.present(id));
            supervisor.release(id); // Must not discard unresolved handle/result.
            gate.failStop = false;
            assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id));
            assertEquals(Optional.of(false), supervisor.present(id));
            assertEquals(0, supervisor.endFacts(id).exitCode());
            assertNull(supervisor.endFacts(id).eof());
            assertNull(supervisor.endFacts(id).signal());
            assertNull(supervisor.endFacts(id).stderrTail());
            supervisor.release(id);
            assertEquals(Optional.of(false), supervisor.present(id), "release cannot erase PG tombstone");
        } finally { supervisor.stop(id); supervisor.release(id); }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void stopReapsSetsidDoubleForkAndLeavesConcurrentRunAlone() throws Exception {
        var gate = new MemoryGate();
        var supervisor = linuxSupervisor(gate);
        String a = "catalog-" + UUID.randomUUID(), b = "catalog-" + UUID.randomUUID();
        supervisor.launch(a, spec("import os,signal,time; p=os.fork(); exec('if p == 0:\\n os.setsid()\\n if os.fork(): os._exit(0)\\n signal.signal(signal.SIGTERM,signal.SIG_IGN)\\n while True: time.sleep(.01)\\n'); os._exit(9)"));
        supervisor.launch(b, spec("import time; time.sleep(30)"));
        try {
            Thread.sleep(150);
            assertEquals(Optional.of(true), supervisor.present(a));
            assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(a));
            assertEquals(9, supervisor.endFacts(a).exitCode());
            assertEquals(Optional.of(true), supervisor.present(b));
        } finally { supervisor.stop(a); supervisor.stop(b); supervisor.release(a); supervisor.release(b); }
    }

    private static byte[] read(java.io.InputStream stream) {
        try { return stream.readAllBytes(); } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private LaunchSpec spec(String code) { return new LaunchSpec("/usr/bin/python3", List.of("-c", code), temporary, Map.of(), Duration.ofSeconds(2)); }
    private ContainerProcessSupervisor supervisor(MemoryGate gate) {
        return new ContainerProcessSupervisor(gate, LOCAL, temporary.resolve("python"), temporary.resolve("helper.py"), temporary.resolve("state"), temporary.resolve("socket"));
    }
    private ContainerProcessSupervisor linuxSupervisor(MemoryGate gate) throws Exception {
        Path root = Path.of(System.getProperty("agentsmaster.container.helper", "../../ops/docker/runtime/run_helper.py")).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(root), "real Python helper required: " + root);
        Path state = Files.createDirectory(temporary.resolve("state"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        // Short paths are part of Unix domain socket transport, independent of Maven's temp prefix.
        Path socket = Files.createTempDirectory(Path.of("/tmp"), "t18j-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        sockets.add(socket);
        return new ContainerProcessSupervisor(gate, LOCAL, Path.of("/usr/bin/python3"), root, state, socket);
    }

    @AfterEach void removeOnlyOwnedTemporarySockets() throws Exception {
        for (Path root : sockets) {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    static final class MemoryGate implements ContainerExecutionGate {
        final Map<String, Execution> executions = new HashMap<>();
        boolean failFind, failStop, failRunning, failPrepareAfterCommit;
        boolean allowed = true;
        @Override public Admission admission(LocalBinding binding) { return new Admission(allowed, "accepted", 1, 1); }
        @Override public Intent prepareLaunch(LocalBinding binding, String id, Kind kind, String hash) {
            if (executions.containsKey(id)) throw new IllegalStateException("duplicate intent");
            Intent intent = new Intent(UUID.randomUUID().toString(), id, kind, "a".repeat(64), 1, binding.incarnation(), hash);
            executions.put(id, new Execution(id, Phase.UNCERTAIN, intent, null));
            if (failPrepareAfterCommit) throw new IllegalStateException("commit acknowledgement lost");
            return intent;
        }
        @Override public boolean recordNeverSubmitted(LocalBinding binding, String id) { return false; }
        @Override public void recordRunning(Intent intent) {
            if (failRunning) throw new IllegalStateException("recordRunning acknowledgement lost");
            executions.put(intent.executionId(), new Execution(intent.executionId(), Phase.RUNNING, intent, null));
        }
        @Override public void recordStopped(Intent intent, StopFact fact) {
            if (failStop) throw new IllegalStateException("database unavailable or maintenance frozen");
            assertEquals(StopBasis.HELPER_ECHILD, fact.basis());
            assertNotNull(fact.evidence());
            executions.put(intent.executionId(), new Execution(intent.executionId(), Phase.STOP_CONFIRMED, intent, fact));
        }
        @Override public Optional<Execution> find(String id) {
            if (failFind) throw new IllegalStateException("database unavailable");
            return Optional.ofNullable(executions.get(id));
        }
        @Override public List<Execution> unresolved() { return executions.values().stream().filter(e -> e.stop() == null).toList(); }
    }
}
