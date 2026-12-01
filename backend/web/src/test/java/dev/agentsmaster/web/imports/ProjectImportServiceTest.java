package dev.agentsmaster.web.imports;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The two bounds on a child process, observed without a database and without a ten-minute wait.
 *
 * <p>The proxy for git is a JVM started from source: it is the one executable this suite can rely on
 * everywhere, and it can hold its standard output open exactly like a stalled git whose helper inherited
 * the pipe. Replacing the child is what makes "the deadline passed" observable in a test rather than
 * after {@code COMMAND_TIMEOUT}.
 */
class ProjectImportServiceTest {

    @TempDir
    Path root;

    @BeforeEach
    void projectsDirectory() throws IOException {
        Files.createDirectories(root.resolve("projects"));
    }

    @Test
    void aChildThatHoldsItsOutputOpenTimesOutAndIsReclaimed() throws Exception {
        var started = new ArrayList<Process>();
        var calls = new AtomicInteger();
        var service = service(Duration.ofSeconds(5), 1 << 20, builder -> {
            Process child = calls.getAndIncrement() == 0
                // Writes one line, then keeps stdout open without exiting: the shape readAllBytes() waits on.
                ? start(fake("SilentGit", "System.out.println(\"Cloning into 'app'...\"); System.out.flush();"
                    + " Thread.sleep(600_000);"))
                : start(fake("QuickGit", "System.out.println(\"ok\");"));
            started.add(child);
            return child;
        });

        long began = System.nanoTime();
        var timedOut = service.clone("https://example.invalid/app.git", null, root.resolve("attempt-1"));
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - began).toMillis();

        assertEquals("CLONE_TIMEOUT", timedOut.code(),
            "a child that never closes its pipe still has to reach the deadline");
        assertTrue(elapsedMillis < 60_000,
            "the deadline bounds the call, not the child's cooperation: " + elapsedMillis + " ms");
        Process hung = started.getFirst();
        assertFalse(hung.isAlive(), "the timed out child is reaped, not left running");
        assertTrue(ProcessHandle.of(hung.pid()).map(handle -> !handle.isAlive()).orElse(true),
            "no live process is left behind for pid " + hung.pid());

        // The import loop is not wedged: the same service runs another command after the timeout.
        var next = service.clone("https://example.invalid/app.git", null, root.resolve("attempt-2"));
        assertTrue(next.ok(), "a later import still runs after a timed out one: " + next);
    }

    @Test
    void chattyOutputIsTruncatedInsteadOfBuffered() throws Exception {
        Path source = fake("ChattyGit", "for (int i = 0; i < 200_000; i++) System.out.print('x');");

        var outcome = BoundedProcess.run(new ProcessBuilder(javaBinary(), source.toString()),
            Duration.ofSeconds(60), 4096, ProcessBuilder::start);

        assertFalse(outcome.timedOut());
        assertEquals(0, outcome.exitCode());
        assertTrue(outcome.output().length() <= 4096,
            "output kept in memory is bounded: " + outcome.output().length());
        assertTrue(outcome.truncated(), "truncation is reported, not silent");
    }

    private ProjectImportService service(Duration commandTimeout, int outputLimit,
                                         BoundedProcess.Starter starter) {
        // Only the clone path is exercised: the repository collaborators are unreachable here, and the
        // transaction manager only needs a DataSource to exist.
        return new ProjectImportService(null, new DriverManagerDataSource(), null, null, null, null,
            root.resolve("projects"), "git", commandTimeout, outputLimit, starter,
            (current, ref) -> {
                throw new AssertionError("this unit test never starts an import");
            });
    }

    /** A child from a Java source file: cross-platform, and it can block for as long as the test needs. */
    private Path fake(String name, String body) throws IOException {
        Path source = root.resolve(name + ".java");
        Files.writeString(source, "public class " + name + " {"
            + " public static void main(String[] args) throws Exception { " + body + " } }");
        return source;
    }

    private static Process start(Path source) throws IOException {
        return new ProcessBuilder(javaBinary(), source.toString()).redirectErrorStream(true).start();
    }

    private static String javaBinary() {
        String executable = System.getProperty("os.name", "").toLowerCase().startsWith("windows")
            ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable).toString();
    }
}
