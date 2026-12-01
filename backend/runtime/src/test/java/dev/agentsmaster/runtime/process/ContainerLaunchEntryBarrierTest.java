package dev.agentsmaster.runtime.process;

import dev.agentsmaster.persistence.container.ContainerExecutionGate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import dev.agentsmaster.persistence.container.ContainerProofCodec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledOnOs(OS.LINUX)
@Timeout(value = 25, unit = TimeUnit.SECONDS)
class ContainerLaunchEntryBarrierTest {
    @TempDir Path temporary;
    private static final LocalBinding LOCAL = new LocalBinding("installation", "deployment", "storage", "restore", "incarnation");

    static final class BarrierGate implements ContainerExecutionGate {
        final ContainerLaunchEntryTest.MemoryGate delegate = new ContainerLaunchEntryTest.MemoryGate();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch proceed = new CountDownLatch(1);
        volatile String seenHash;
        @Override public Admission admission(LocalBinding b) { return delegate.admission(b); }
        @Override public Intent prepareLaunch(LocalBinding b, String id, Kind kind, String hash) {
            seenHash = hash;
            entered.countDown();
            try {
                if (!proceed.await(5, TimeUnit.SECONDS)) throw new AssertionError("gate barrier expired");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("gate barrier interrupted", e);
            }
            return delegate.prepareLaunch(b, id, kind, hash);
        }
        @Override public boolean recordNeverSubmitted(LocalBinding b, String id) { return delegate.recordNeverSubmitted(b, id); }
        @Override public void recordRunning(Intent i) { delegate.recordRunning(i); }
        @Override public void recordStopped(Intent i, StopFact f) { delegate.recordStopped(i, f); }
        @Override public Optional<Execution> find(String id) { return delegate.find(id); }
        @Override public List<Execution> unresolved() { return delegate.unresolved(); }
    }

    static Set<Long> children() {
        Set<Long> result = new HashSet<>();
        ProcessHandle.current().children().forEach(p -> result.add(p.pid()));
        return result;
    }

    @Test void replacedEntryBeforeHelperSpawnMustRemainUnknown() throws Exception {
        Path python = Path.of("/usr/bin/python3").toRealPath();
        Path first = temporary.resolve("python-original"), second = temporary.resolve("python-replacement");
        Files.copy(python, first, StandardCopyOption.COPY_ATTRIBUTES);
        Files.copy(python, second, StandardCopyOption.COPY_ATTRIBUTES);
        assertTrue(Files.isExecutable(first)); assertTrue(Files.isExecutable(second));
        assertFalse(Files.isSameFile(first, second), "two independent executable files");
        Path link = temporary.resolve("named-entry");
        Files.createSymbolicLink(link, first);
        BasicFileAttributes named = Files.readAttributes(link, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        BasicFileAttributes target = Files.readAttributes(first, BasicFileAttributes.class);
        assumeTrue(named.fileKey() != null && target.fileKey() != null, "fileKey required for identity");
        LaunchEntry before = LaunchEntry.capture(link.toString()).orElseThrow();
        Path helper = Path.of(System.getProperty("agentsmaster.container.helper",
            "../../ops/docker/runtime/run_helper.py")).toAbsolutePath();
        Path state = Files.createTempDirectory(temporary, "state-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path socket = Files.createTempDirectory(Path.of("/tmp"), "amce-barrier-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        BarrierGate gate = new BarrierGate();
        ContainerProcessSupervisor supervisor = new ContainerProcessSupervisor(gate, LOCAL, Path.of("/usr/bin/python3"), helper, state, socket);
        String code = "import os,sys; print(str(os.getpid())+'|'+os.readlink('/proc/self/exe'),flush=True); sys.stdin.buffer.read(1)";
        LaunchSpec spec = new LaunchSpec(link.toString(), List.of("-u", "-c", code), temporary.toAbsolutePath(), Map.of("AM_SYNTH", "synthetic"), Duration.ofSeconds(2));
        String expectedHash = ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput(spec.executable(), spec.arguments(), spec.workingDirectory().normalize().toString(), spec.environment()));
        String id = "catalog-" + UUID.randomUUID();
        Set<Long> initialChildren = children();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<RunHandle> launching = executor.submit(() -> supervisor.launch(id, spec));
        ProcessHandle helperProcess = null, workload = null;
        boolean launched = false;
        try {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS), "real prepareLaunch barrier reached");
            assertFalse(launching.isDone());
            assertEquals(initialChildren, children(), "helper has not started at the barrier");
            assertEquals(expectedHash, gate.seenHash);
            assertEquals(first.toRealPath(), link.toRealPath());
            Path replacement = temporary.resolve("replacement-link");
            Files.createSymbolicLink(replacement, second);
            Files.move(replacement, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            assertEquals(second.toRealPath(), link.toRealPath());
            assertFalse(before.unchanged(), "original observed identity changed before helper spawn");
            gate.proceed.countDown();
            RunHandle handle = launching.get(8, TimeUnit.SECONDS);
            launched = true;
            helperProcess = ProcessHandle.of(handle.pid()).orElseThrow();
            var helperStart = helperProcess.info().startInstant().orElseThrow();
            BufferedReader reader = new BufferedReader(new InputStreamReader(supervisor.io(id).stdout(), StandardCharsets.UTF_8));
            Future<String> lineFuture = executor.submit(reader::readLine);
            String line = lineFuture.get(4, TimeUnit.SECONDS);
            assertNotNull(line, "real workload handshake");
            String[] fields = line.split("\\|", -1);
            assertEquals(2, fields.length);
            workload = ProcessHandle.of(Long.parseLong(fields[0])).orElseThrow();
            var workloadStart = workload.info().startInstant().orElseThrow();
            System.out.printf("OWNED barrier run=%s helper=%d helperStart=%s workload=%d workloadStart=%s exe=%s%n", id, helperProcess.pid(), helperStart, workload.pid(), workloadStart, fields[1]);
            assertNotEquals(helperProcess.pid(), workload.pid());
            assertEquals(second.toRealPath(), Path.of(fields[1]).toRealPath(), "actual workload ran the replacement binary");
            assertEquals(link.toString(), spec.executable());
            assertEquals(expectedHash, gate.delegate.lastHash);
            assertEquals(1, gate.delegate.prepares);
            assertEquals(1, gate.delegate.running);
            assertTrue(supervisor.startedEntry(id).isEmpty(), "replaced prelaunch entry cannot be published");
        } finally {
            gate.proceed.countDown();
            if (!launching.isDone()) {
                try { launching.get(8, TimeUnit.SECONDS); launched = true; } catch (ExecutionException ignored) { }
            }
            try {
                if (launched || supervisor.present(id).orElse(false)) {
                    StopOutcome outcome = supervisor.stop(id);
                    System.out.println("OWNED barrier stop run=" + id + " outcome=" + outcome.getClass().getSimpleName());
                    assertInstanceOf(StopOutcome.Stopped.class, outcome);
                    supervisor.release(id);
                    if (workload != null) { workload.onExit().get(5, TimeUnit.SECONDS); assertFalse(workload.isAlive()); }
                    if (helperProcess != null) { helperProcess.onExit().get(5, TimeUnit.SECONDS); assertFalse(helperProcess.isAlive()); }
                }
            } finally {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
                try (var files = Files.walk(socket)) {
                    for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }
}
