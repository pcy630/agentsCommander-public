package dev.agentsmaster.runtime.process;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Real local launches; file changes only affect disposable fixture files. */
@Timeout(12)
class LocalLaunchEntryTest {
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java").toAbsolutePath();
    private static final Path CWD = Path.of("").toAbsolutePath();
    private static final Duration STOP = Duration.ofSeconds(2);
    @TempDir Path temporary;

    @Test void acceptedAbsoluteEntrySurvivesExitUntilRelease() throws Exception {
        assumeTrue(hasFileIdentity(JAVA), "positive identity requires named and target fileKey");
        var supervisor = new LocalProcessSupervisor();
        assertTrue(supervisor.startedEntry("entry-java").isEmpty());
        try (var run = new OwnedRun(supervisor, "entry-java", javaSpec(JAVA.toString(), Map.of()))) {
            run.ready();
            var observed = supervisor.startedEntry(run.id).orElseThrow();
            assertEquals(JAVA, observed.path());
            assertEquals(JAVA.toRealPath(), observed.realPath());
            assertTrue(observed.unchanged());
            assertTrue(LaunchEntry.capture(JAVA.toString()).orElseThrow().matches(observed));
            supervisor.io(run.id).stdin().close();
            run.ended();
            assertEquals(0, supervisor.endFacts(run.id).exitCode());
            assertTrue(supervisor.startedEntry(run.id).orElseThrow().matches(observed),
                "a natural exit does not erase the accepted entry fact");
        }
        assertTrue(supervisor.startedEntry("entry-java").isEmpty(), "release forgets the fact");
    }

    @Test void aBareCommandCannotBorrowItsPreflightPath() throws Exception {
        var supervisor = new LocalProcessSupervisor();
        try (var run = new OwnedRun(supervisor, "entry-bare", javaSpec("java", Map.of("PATH", JAVA.getParent().toString())))) {
            run.ready();
            assertTrue(supervisor.startedEntry(run.id).isEmpty(), "resolved preflight is not actual argv");
            assertTrue(LaunchEntry.capture("java").isEmpty());
            assertTrue(LaunchEntry.capture("./java").isEmpty());
        }
    }

    @Test void unknownRefusedAndLegacySupervisorsHaveNoEntry() {
        var supervisor = new LocalProcessSupervisor();
        assertTrue(supervisor.startedEntry("never").isEmpty());
        var missing = new LaunchSpec(temporary.resolve("absent.exe").toString(), List.of(), temporary, Map.of(), STOP);
        assertThrows(LaunchRefusedException.class, () -> supervisor.launch("entry-refused", missing));
        assertTrue(supervisor.startedEntry("entry-refused").isEmpty());
        ProcessSupervisor legacy = new ProcessSupervisor() {
            public RunHandle launch(String id, LaunchSpec spec) { throw new UnsupportedOperationException(); }
            public StopOutcome stop(String id) { return StopOutcome.unconfirmed("fixture"); }
            public EndFacts endFacts(String id) { return EndFacts.unknown(); }
        };
        assertEquals(Optional.empty(), legacy.startedEntry("legacy"));
    }

    @Test void replacingTheAcceptedFileRevokesItsEntryObservation() throws Exception {
        Path entry = script("replace");
        assumeTrue(hasFileIdentity(entry), "replacement identity requires named and target fileKey");
        var supervisor = new LocalProcessSupervisor();
        try (var run = new OwnedRun(supervisor, "entry-replaced", scriptSpec(entry))) {
            run.ended();
            var observed = supervisor.startedEntry(run.id).orElseThrow();
            byte[] sameContents = Files.readAllBytes(entry);
            Files.move(entry, temporary.resolve("previous-entry"));
            Files.write(entry, sameContents);
            executable(entry);
            assertFalse(observed.unchanged(), "same path and contents do not preserve the file identity");
            assertTrue(supervisor.startedEntry(run.id).isEmpty());
        }
    }

    @Test void changingOrRemovingTheAcceptedFileContributesNoCurrentObservation() throws Exception {
        Path entry = script("modify");
        assumeTrue(hasFileIdentity(entry), "modification identity requires named and target fileKey");
        var supervisor = new LocalProcessSupervisor();
        try (var run = new OwnedRun(supervisor, "entry-modified", scriptSpec(entry))) {
            run.ended();
            assertTrue(supervisor.startedEntry(run.id).isPresent());
            Files.writeString(entry, WINDOWS ? "@echo off\r\nexit /b 0\r\nrem changed\r\n" : "#!/bin/sh\nexit 0\n# changed\n");
            assertTrue(supervisor.startedEntry(run.id).isEmpty());
            Files.delete(entry);
            assertTrue(supervisor.startedEntry(run.id).isEmpty());
        }
    }

    @Test void unavailableIdentityStillLaunchesButRemainsUnknownUntilRelease() throws Exception {
        assumeTrue(!hasFileIdentity(JAVA), "exercises the missing fileKey branch only");
        var supervisor = new LocalProcessSupervisor();
        assertTrue(supervisor.startedEntry("entry-no-key").isEmpty());
        try (var run = new OwnedRun(supervisor, "entry-no-key", javaSpec(JAVA.toString(), Map.of()))) {
            run.ready();
            assertTrue(supervisor.startedEntry(run.id).isEmpty(), "missing fileKey must stay unknown after start");
            supervisor.io(run.id).stdin().close();
            run.ended();
            assertEquals(0, supervisor.endFacts(run.id).exitCode());
            assertTrue(supervisor.startedEntry(run.id).isEmpty(), "exit cannot manufacture identity");
        }
        assertTrue(supervisor.startedEntry("entry-no-key").isEmpty(), "release keeps identity unknown");
    }

    private static boolean hasFileIdentity(Path path) throws Exception {
        var named = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var target = Files.readAttributes(path.toRealPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return named.fileKey() != null && target.fileKey() != null;
    }

    private Path script(String name) throws Exception {
        Path entry = temporary.resolve(name + (WINDOWS ? ".cmd" : ".sh"));
        Files.writeString(entry, WINDOWS ? "@echo off\r\nexit /b 0\r\n" : "#!/bin/sh\nexit 0\n");
        executable(entry);
        return entry;
    }

    private static void executable(Path entry) throws Exception {
        if (!WINDOWS) Files.setPosixFilePermissions(entry, PosixFilePermissions.fromString("rwx------"));
    }

    private LaunchSpec scriptSpec(Path entry) {
        return new LaunchSpec(entry.toString(), List.of(), temporary, Map.of(), STOP);
    }

    private static LaunchSpec javaSpec(String executable, Map<String, String> environment) {
        return new LaunchSpec(executable, List.of("-cp", System.getProperty("java.class.path"), WaitingChild.class.getName()), CWD, environment, STOP);
    }

    private static final class OwnedRun implements AutoCloseable {
        final LocalProcessSupervisor supervisor;
        final String id;
        Thread reader;
        OwnedRun(LocalProcessSupervisor supervisor, String id, LaunchSpec spec) {
            this.supervisor = supervisor; this.id = id;
            supervisor.launch(id, spec);
        }
        void ready() throws Exception {
            var value = new FutureTask<String>(() -> new BufferedReader(new InputStreamReader(
                supervisor.io(id).stdout(), StandardCharsets.UTF_8)).readLine());
            reader = Thread.ofVirtual().start(value);
            assertEquals("READY", value.get(4, TimeUnit.SECONDS));
        }
        void ended() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (supervisor.endFacts(id).exitCode() == null && System.nanoTime() < deadline)
                Thread.sleep(10);
            assertNotNull(supervisor.endFacts(id).exitCode(), "fixture must exit within its bound");
        }
        public void close() throws Exception {
            try {
                try { supervisor.io(id).stdin().close(); } catch (Exception ignored) { }
                assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id), "owned fixture stop must be confirmed");
            } finally {
                if (reader != null) {
                    reader.join(Duration.ofSeconds(2));
                    assertFalse(reader.isAlive(), "fixture output reader must finish");
                }
                supervisor.release(id);
            }
        }
    }

    public static class WaitingChild {
        public static void main(String[] args) throws Exception {
            System.out.println("READY"); System.out.flush(); System.in.read();
        }
    }
}
