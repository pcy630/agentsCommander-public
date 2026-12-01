package dev.agentsmaster.runner.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The deployment lock replaces PG advisory-lock election (SOP T1.4).
 *
 * <p>The behaviour that matters operationally is the refusal: a second application on the same
 * deployment directory must fail to start rather than dispatch the same queued run, and the refusal
 * must name the process that already owns it so an operator can act on it.
 *
 * <p>The cross-JVM cases use a real second JVM. On Linux, closing any descriptor of a locked file
 * releases every lock this process holds on that file, so a refused acquire must not open a second
 * descriptor at all. Windows does not have that behaviour; the same tests are the normal control
 * there, and the Linux counterexample is executed by the integrator.
 */
class DeploymentLockTest {

    @TempDir
    Path directory;

    /** Probe sources and logs; kept away from the deployment directory under test. */
    @TempDir
    Path scratch;

    @Test
    void acquiringCreatesTheLockFileAndRecordsItsOwner() throws Exception {
        try (var lock = DeploymentLock.acquire(directory)) {
            assertTrue(Files.exists(directory.resolve(DeploymentLock.FILE_NAME)));
            String owner = DeploymentLock.recordedOwner(directory);
            assertTrue(owner.contains("pid=" + ProcessHandle.current().pid()), owner);
            assertTrue(owner.contains("startedAt="), owner);
            assertEquals(directory.toAbsolutePath().normalize(), lock.directory());
        }
        assertFalse(Files.exists(directory.resolve(DeploymentLock.OWNER_FILE_NAME)),
            "the stale-owner record must not outlive the lock");
    }

    @Test
    void aSecondAcquireOnTheSameDirectoryIsRefusedAndNamesTheOwner() throws Exception {
        try (var first = DeploymentLock.acquire(directory)) {
            var refusal = assertThrows(DeploymentLock.Unavailable.class, () -> DeploymentLock.acquire(directory));
            assertTrue(refusal.getMessage().contains("already owns this directory"), refusal.getMessage());
            assertTrue(refusal.getMessage().contains("pid=" + ProcessHandle.current().pid()),
                "the refusal must name the process holding the lock: " + refusal.getMessage());
        }
    }

    @Test
    void theDirectoryCanBeDeployedAgainAfterTheLockIsReleased() {
        var first = DeploymentLock.acquire(directory);
        first.close();

        try (var second = DeploymentLock.acquire(directory)) {
            assertEquals(directory.toAbsolutePath().normalize(), second.directory());
        }
    }

    @Test
    void aMissingDeploymentDirectoryIsCreated() {
        Path nested = directory.resolve("releases").resolve("current");
        try (var lock = DeploymentLock.acquire(nested)) {
            assertTrue(Files.isDirectory(nested));
            assertEquals(nested.toAbsolutePath().normalize(), lock.directory());
        }
    }

    @Test
    void twoDeploymentsDoNotShareALock() {
        Path other = directory.resolve("other");
        try (var first = DeploymentLock.acquire(directory); var second = DeploymentLock.acquire(other)) {
            assertEquals(DeploymentLock.FILE_NAME, first.file().getFileName().toString());
            assertEquals(DeploymentLock.FILE_NAME, second.file().getFileName().toString());
        }
    }

    /**
     * A refused acquire inside this JVM must never touch the descriptor the first owner holds: an
     * independent process is refused before and after the in-JVM refusal, and can acquire only once
     * the first owner closes. On Linux the pre-fix class fails the second child assertion.
     */
    @Test
    void sameJvmRefusalCannotReleaseExistingCrossJvmLock() throws Exception {
        Path deployment = Files.createDirectories(directory.resolve("deploy"));
        var first = DeploymentLock.acquire(deployment);
        try {
            assertRefusedInChild(deployment, "an independent process before the same-JVM refusal");

            var refusal = assertThrows(DeploymentLock.Unavailable.class,
                () -> DeploymentLock.acquire(deployment));
            assertTrue(refusal.getMessage().contains("already owns this directory"), refusal.getMessage());

            assertRefusedInChild(deployment, "an independent process after the same-JVM refusal");
        } finally {
            first.close();
        }
        assertAcquiredInChild(deployment, "an independent process after the first owner closed");
    }

    /** A directory alias is the same deployment even when its path string differs. */
    @Test
    void directoryAliasIsRefusedAndCannotReleaseTheRealLock() throws Exception {
        Path real = Files.createDirectories(directory.resolve("real"));
        Path alias = directory.resolve("alias");
        createAlias(real, alias);

        var first = DeploymentLock.acquire(real);
        try {
            var refusal = assertThrows(DeploymentLock.Unavailable.class, () -> DeploymentLock.acquire(alias));
            assertTrue(refusal.getMessage().contains("already owns this directory"), refusal.getMessage());

            assertRefusedInChild(real, "an independent process after the alias refusal");
        } finally {
            first.close();
        }
        assertAcquiredInChild(alias, "an independent process through the alias after the owner closed");
    }

    /** Concurrent acquires share one registration boundary: one owner, the rest refused. */
    @Test
    void concurrentSameJvmAcquiresElectOneOwnerWithoutReleasingItsLock() throws Exception {
        Path deployment = Files.createDirectories(directory.resolve("concurrent"));
        int contenders = 8;
        var ready = new CountDownLatch(contenders);
        var start = new CountDownLatch(1);
        var acquired = new CopyOnWriteArrayList<DeploymentLock>();
        var refused = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(contenders);
        try {
            var futures = new ArrayList<Future<?>>();
            for (int index = 0; index < contenders; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        acquired.add(DeploymentLock.acquire(deployment));
                    } catch (DeploymentLock.Unavailable expected) {
                        refused.incrementAndGet();
                    }
                    return null;
                }));
            }
            assertTrue(ready.await(30, TimeUnit.SECONDS), "all contenders must reach the barrier");
            start.countDown();
            for (var future : futures) future.get(60, TimeUnit.SECONDS);

            assertEquals(1, acquired.size(), "exactly one in-JVM acquire must win");
            assertEquals(contenders - 1, refused.get(), "every losing attempt must be refused");
            assertRefusedInChild(deployment, "an independent process while the sole owner holds the lock");
        } finally {
            executor.shutdownNow();
            try {
                assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS),
                    "contending acquires must finish before their locks are released");
            } finally {
                for (var lock : acquired) lock.close();
            }
        }
        assertAcquiredInChild(deployment, "an independent process after the sole owner closed");
    }

    /**
     * Closing a stale handle twice must not delete the record of the owner that took over in
     * between: otherwise an operator loses the only hint naming the live process.
     */
    @Test
    void closingAStaleHandleCannotAffectTheNextOwner() throws Exception {
        var first = DeploymentLock.acquire(directory);
        first.close();

        var second = DeploymentLock.acquire(directory);
        try {
            first.close();

            String owner = DeploymentLock.recordedOwner(directory);
            assertTrue(owner.contains("pid=" + ProcessHandle.current().pid()),
                "the live owner's record must survive a stale close: " + owner);
            var refusal = assertThrows(DeploymentLock.Unavailable.class,
                () -> DeploymentLock.acquire(directory));
            assertTrue(refusal.getMessage().contains("pid=" + ProcessHandle.current().pid()),
                "the refusal must still name the live owner: " + refusal.getMessage());

            assertRefusedInChild(directory, "an independent process after the stale close");
        } finally {
            second.close();
        }
    }

    private void assertRefusedInChild(Path deployment, String when) throws Exception {
        Child child = acquireInChild(deployment);
        assertEquals(10, child.exitCode(), when + " must be refused, output: " + child.output());
        assertTrue(child.output().contains("REFUSED"), when + " must say why: " + child.output());
    }

    private void assertAcquiredInChild(Path deployment, String when) throws Exception {
        Child child = acquireInChild(deployment);
        assertEquals(0, child.exitCode(), when + " must acquire the lock, output: " + child.output());
        assertTrue(child.output().contains("ACQUIRED"), when + " must report the acquisition: " + child.output());
    }

    private Child acquireInChild(Path deployment) throws Exception {
        Path source = scratch.resolve("DeploymentLockProbe.java");
        Files.writeString(source, PROBE_SOURCE, StandardCharsets.UTF_8);
        Path output = Files.createTempFile(scratch, "lock-probe-", ".log");
        String classpath = Path.of(DeploymentLock.class.getProtectionDomain().getCodeSource()
            .getLocation().toURI()).toString();
        var builder = new ProcessBuilder(javaExecutable(), "-cp", classpath, source.toString(),
            deployment.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(output.toFile());

        var process = builder.start();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                String partial = Files.readString(output, StandardCharsets.UTF_8);
                process.destroyForcibly();
                process.waitFor(30, TimeUnit.SECONDS);
                fail("the lock probe (pid " + process.pid() + ") did not exit; output " + output + ":\n" + partial);
            }
            return new Child(process.exitValue(), Files.readString(output, StandardCharsets.UTF_8));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(30, TimeUnit.SECONDS);
            }
        }
    }

    private void createAlias(Path target, Path alias) throws Exception {
        try {
            Files.createSymbolicLink(alias, target);
            return;
        } catch (IOException | UnsupportedOperationException noSymbolicLink) {
            if (!windows()) throw noSymbolicLink;
        }

        Path log = Files.createTempFile(scratch, "mklink-", ".log");
        var builder = new ProcessBuilder("cmd", "/c", "mklink", "/J", alias.toString(), target.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        var process = builder.start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                String partial = Files.readString(log, StandardCharsets.UTF_8);
                process.destroyForcibly();
                process.waitFor(30, TimeUnit.SECONDS);
                fail("mklink (pid " + process.pid() + ") did not finish; log " + log + ":\n" + partial);
            }
            assertTrue(process.exitValue() == 0,
                "cannot create a directory alias for the lock test; log " + log + ":\n"
                    + Files.readString(log, StandardCharsets.UTF_8));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(30, TimeUnit.SECONDS);
            }
        }
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
    }

    private static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private record Child(int exitCode, String output) {}

    /** Run with {@code java Probe.java}; exit 0 acquired, exit 10 refused, so stdout cannot lie. */
    private static final String PROBE_SOURCE = """
        import dev.agentsmaster.runner.queue.DeploymentLock;
        import java.nio.file.Path;

        public class DeploymentLockProbe {
            public static void main(String[] args) {
                try (DeploymentLock lock = DeploymentLock.acquire(Path.of(args[0]))) {
                    System.out.println("ACQUIRED " + lock.file());
                } catch (DeploymentLock.Unavailable refused) {
                    System.out.println("REFUSED " + refused.getMessage());
                    System.exit(10);
                }
            }
        }
        """;
}
