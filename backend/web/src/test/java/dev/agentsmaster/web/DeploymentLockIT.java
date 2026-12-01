package dev.agentsmaster.web;

import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.StartupReaper;
import dev.agentsmaster.runtime.process.TaskRunFacts;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * One deployment, one process (design §3.4, F22/C2).
 *
 * <p>The lock is taken before the startup sweep, the import recovery and the queue: a second process on
 * the same deployment root must die before it can clean up after the first one's healthy runs. This suite
 * proves all three parts of that sentence against a real database and a real second JVM — the second
 * process exits non-zero, it never reads the startup inventory, and the first process's in-flight run is
 * left exactly as it was.
 *
 * <p>The refusal is exercised in the order that exposed the Linux lock-lifecycle defect: an independent
 * process is refused, a second context in this JVM is refused, and another independent process must
 * still be refused. Every child JVM this test starts is terminated and reaped before this class releases
 * the first context or drops its schema; a timeout preserves the child's pid, output and a thread dump.
 */
class DeploymentLockIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration SECOND_PROCESS_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration HUNG_CHILD_TIMEOUT = Duration.ofSeconds(15);
    private static final int EXCERPT_LIMIT = 20_000;
    /** Surefire runs in the module directory; this survives the per-test temp directories. */
    private static final Path DIAGNOSTICS = Path.of("target", "deployment-lock-it");
    private static String url, user, password;
    private static JdbcTemplate admin;
    private static final List<String> schemas = new ArrayList<>();

    /** Counts the startup inventory reads of the contexts created by this class. */
    private static final AtomicInteger inventoryReads = new AtomicInteger();

    @TempDir Path deploymentRoot;
    @TempDir Path authDir;

    @BeforeAll static void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
    }

    @AfterAll static void cleanup() {
        for (String schema : schemas) admin.execute("drop schema " + schema + " cascade");
    }

    @Test
    void secondJvmDifferentPortCannotStartSweepOrDispatch() throws Exception {
        String schema = createSchema("lock");
        var dataSource = source(schema);
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
        Path root = deploymentRoot.resolve("srv/agentsmaster");
        Path key = authKey();

        var first = boot(dataSource, root, key, "0");
        try {
            // A run that still owns execution, seeded after the first process finished its own sweep. If
            // the second process got as far as a sweep, this row would be interrupted and released.
            UUID runId = seedOccupyingRun(dataSource);
            inventoryReads.set(0);

            // The defect's platform is Linux: a refused same-JVM acquire closed a second descriptor and
            // released the first process's OS lock. Both independent processes must be refused around
            // that in-JVM attempt, and the first run must stay untouched throughout.
            assertRefused(launchSecondProcess(dataSource, root, key, freePort(), SECOND_PROCESS_TIMEOUT),
                "the independent process before the same-JVM refusal");
            assertRunUntouched(dataSource, runId);

            var failure = assertThrows(Exception.class, () -> boot(dataSource, root, key, Integer.toString(freePort())),
                "a second context on the same deployment root must not start");

            assertTrue(causeChain(failure).contains("deployment lock"), causeChain(failure));
            assertEquals(0, inventoryReads.get(),
                "the second process exits before it reads the startup inventory");

            assertRefused(launchSecondProcess(dataSource, root, key, freePort(), SECOND_PROCESS_TIMEOUT),
                "the independent process after the same-JVM refusal");
            assertRunUntouched(dataSource, runId);
        } finally {
            first.close();
        }
    }

    /** A timed-out child must be killed and reaped, with its output retained in the failure report. */
    @Test
    void timedOutChildIsDestroyedAndDiagnosticsArePreserved() throws Exception {
        Path log = Files.createTempFile(authDir, "hung-child-", ".log");
        var builder = new ProcessBuilder(hungCommand());
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());

        var failure = assertThrows(AssertionError.class, () -> runChild(builder, log, HUNG_CHILD_TIMEOUT,
            "the deliberately hung control process", false));

        String message = failure.getMessage();
        assertTrue(message.contains("HUNG_CHILD_STARTED"), "the child output must be preserved: " + message);
        assertTrue(message.contains("terminated: exited=true"), message);
        Matcher kept = Pattern.compile("preserved diagnostics: (.*?); terminated:").matcher(message);
        assertTrue(kept.find(), message);
        assertTrue(Files.exists(Path.of(kept.group(1))), "the diagnostics file must exist: " + message);
        String recorded = Files.readString(Path.of(kept.group(1)), StandardCharsets.UTF_8);
        assertTrue(recorded.contains("exited=true"), recorded);
        assertTrue(recorded.contains("alive=false"), recorded);
        assertTrue(Pattern.compile("exitCode=\\d+").matcher(recorded).find(), recorded);
        Matcher pid = Pattern.compile("\\(pid (\\d+)\\)").matcher(message);
        assertTrue(pid.find(), message);
        long child = Long.parseLong(pid.group(1));
        assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false),
            "the timed-out child must be destroyed and reaped: pid " + child);
    }

    private ConfigurableApplicationContext boot(DriverManagerDataSource dataSource, Path root, Path key,
                                                String port) {
        var app = AgentWorkbenchApplication.application();
        app.addPrimarySources(java.util.Set.of(CountingInventory.class));
        app.setDefaultProperties(Map.of(
            "spring.datasource.url", dataSource.getUrl(), "spring.datasource.username", user,
            "spring.datasource.password", password,
            "agentsmaster.runner.max-active-tasks", "1",
            // A workstation has no user manager; the local supervisor is the shipped development path.
            "agentsmaster.process.supervisor", "local",
            // R03: the stable deployment root, supplied explicitly by the test and by every dev run.
            "agentsmaster.deployment.dir", root.toString(),
            "agentsmaster.auth.origin", "https://localhost:54443",
            "agentsmaster.auth.key-file", key.toString(),
            "spring.main.banner-mode", "off"));
        return app.run("--server.port=" + port);
    }

    private record Child(long pid, int exitCode, String output, Path log) {}

    /**
     * The real second JVM: the same entry point a second {@code systemctl start} would run. Credentials
     * travel through the environment, never through the command line, so they cannot appear in a process
     * listing or in this test's output.
     */
    private Child launchSecondProcess(DriverManagerDataSource dataSource, Path root, Path key, int port,
                                      Duration timeout) throws IOException, InterruptedException {
        Path output = Files.createTempFile(authDir, "second-jvm-", ".log");
        var builder = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", javaExecutable()).toString(),
            "-cp", System.getProperty("java.class.path"),
            "dev.agentsmaster.web.AgentWorkbenchApplication",
            "--server.port=" + port,
            "--spring.main.banner-mode=off");
        builder.environment().put("SPRING_DATASOURCE_URL", dataSource.getUrl());
        builder.environment().put("SPRING_DATASOURCE_USERNAME", user);
        builder.environment().put("SPRING_DATASOURCE_PASSWORD", password);
        builder.environment().put("AGENTSMASTER_DEPLOYMENT_DIR", root.toString());
        builder.environment().put("AGENTSMASTER_PROCESS_SUPERVISOR", "local");
        builder.environment().put("AGENTSMASTER_AUTH_ORIGIN", "https://localhost:54443");
        builder.environment().put("AGENTSMASTER_AUTH_KEY_FILE", key.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(output.toFile());
        return runChild(builder, output, timeout, "the second workbench process", true);
    }

    /**
     * Runs a child owned by this test. On timeout the pid, its output and (for a Java child) a thread
     * dump are preserved first, then the child is forcibly terminated and awaited; the finally block
     * makes sure no path leaves the child alive.
     */
    private Child runChild(ProcessBuilder builder, Path log, Duration timeout, String what, boolean dumpThreads)
            throws IOException, InterruptedException {
        var process = builder.start();
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                long pid = process.pid();
                String output = readLog(log);
                String threads = dumpThreads ? threadDump(pid) : "not captured (not a Java child)";
                Path kept = preserve(what, pid, output, threads);
                process.destroyForcibly();
                boolean exited = process.waitFor(30, TimeUnit.SECONDS);
                String exitCode = exited ? Integer.toString(process.exitValue()) : "n/a";
                boolean alive = process.isAlive();
                appendTermination(kept, exited, exitCode, alive);
                String excerpt = output.length() <= EXCERPT_LIMIT ? output
                    : output.substring(output.length() - EXCERPT_LIMIT);
                fail(what + " (pid " + pid + ") did not exit within " + timeout.toSeconds()
                    + "s; preserved diagnostics: " + kept + "; terminated: exited=" + exited
                    + ", exitCode=" + exitCode + ", alive=" + alive
                    + "\n--- output (tail) ---\n" + excerpt);
            }
            return new Child(process.pid(), process.exitValue(), readLog(log), log);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    // Do not replace the failure that brought us here; the caller's pid assertion
                    // still reports the surviving process.
                    System.err.println(what + " (pid " + process.pid() + ") survived destroyForcibly");
                }
            }
        }
    }

    private static void assertRefused(Child child, String when) {
        assertTrue(child.exitCode() != 0, when + " must exit non-zero; pid=" + child.pid()
            + " log=" + child.log() + " output:\n" + child.output());
        assertTrue(child.output().contains("deployment lock"), when + " must say why; log=" + child.log()
            + " output:\n" + child.output());
    }

    private static Path preserve(String what, long pid, String output, String threads) throws IOException {
        Files.createDirectories(DIAGNOSTICS);
        Path kept = DIAGNOSTICS.resolve(what.replaceAll("[^A-Za-z0-9]+", "-") + "-" + pid + "-"
            + System.nanoTime() + ".log");
        Files.writeString(kept, "=== " + what + " pid=" + pid + " ===\n" + output
            + "\n=== thread dump (jcmd " + pid + " Thread.print) ===\n" + threads + "\n",
            StandardCharsets.UTF_8);
        return kept;
    }

    /** Records what actually happened after the kill, inside the preserved diagnostics file. */
    private static void appendTermination(Path kept, boolean exited, String exitCode, boolean alive)
            throws IOException {
        Files.writeString(kept, System.lineSeparator() + "=== termination ===" + System.lineSeparator()
            + "exited=" + exited + " exitCode=" + exitCode + " alive=" + alive + System.lineSeparator(),
            StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }

    private static String threadDump(long pid) throws InterruptedException {
        Path jcmd = Path.of(System.getProperty("java.home"), "bin", windows() ? "jcmd.exe" : "jcmd");
        if (!Files.isExecutable(jcmd)) return "jcmd not available at " + jcmd;
        try {
            Path dump = Files.createTempFile("deployment-lock-thread-dump-", ".txt");
            var builder = new ProcessBuilder(jcmd.toString(), Long.toString(pid), "Thread.print");
            builder.redirectErrorStream(true);
            builder.redirectOutput(dump.toFile());
            var process = builder.start();
            try {
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                    return "jcmd did not finish for pid " + pid;
                }
                return readLog(dump);
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        } catch (IOException unavailable) {
            return "thread dump unavailable: " + unavailable;
        }
    }

    private static String readLog(Path log) throws IOException {
        return Files.exists(log) ? Files.readString(log, StandardCharsets.UTF_8) : "";
    }

    private static List<String> hungCommand() {
        if (windows()) {
            return List.of("powershell", "-NoProfile", "-NonInteractive", "-Command",
                "Write-Output HUNG_CHILD_STARTED; Start-Sleep -Seconds 300");
        }
        return List.of("/bin/sh", "-c", "echo HUNG_CHILD_STARTED; exec sleep 300");
    }

    private static String javaExecutable() {
        return windows() ? "java.exe" : "java";
    }

    private static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** A run that was claimed and never ended: exactly what the startup sweep exists for. */
    private static UUID seedOccupyingRun(DriverManagerDataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        var projects = new ProjectRepository(jdbc);
        UUID projectId = UUID.randomUUID();
        projects.insert(projectId, "held", heldDirectory(), null, "codex", null);
        UUID conversationId = UUID.randomUUID();
        new OrdinaryRunFixture(jdbc).conversation(conversationId, projectId, "codex", "held chat", null);
        jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?", conversationId);
        UUID runId = UUID.randomUUID();
        var journal = new RunJournal(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        new OrdinaryRunFixture(jdbc).reserve(journal, runId, projectId, conversationId, "work in flight", JSON.createObjectNode(),
            "key-" + runId, "agentsmaster-run-" + runId);
        assertTrue(new TaskRunRepository(jdbc).markStarted(runId));
        return runId;
    }

    private static void assertRunUntouched(DriverManagerDataSource dataSource, UUID runId) {
        var row = new JdbcTemplate(dataSource).queryForMap(
            "select state, end_reason, stopped_at from task_run where run_id=?", runId);
        assertEquals(TaskRunRepository.RUNNING, row.get("state"),
            "the first process's healthy run is never swept by the second one");
        assertNull(row.get("end_reason"));
        assertNull(row.get("stopped_at"));
    }

    private static String heldDirectory() {
        return Path.of(System.getProperty("java.io.tmpdir")).resolve("agentsmaster-held").toString();
    }

    private Path authKey() {
        try {
            if(Files.getFileStore(authDir).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(authDir,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            else Files.getFileAttributeView(authDir,java.nio.file.attribute.AclFileAttributeView.class)
                .setAcl(AuthenticationKeyFileTest.privateAcl(authDir));
            Path key = Files.createTempFile(authDir, "auth-key-", ".bin",AuthenticationKeyFileTest.privateAttributes(authDir));
            Files.write(key, SecureRandom.getSeed(32));
            return key;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String createSchema(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + name);
        schemas.add(name);
        return name;
    }

    private static DriverManagerDataSource source(String schema) {
        return new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            user, password);
    }

    private static String causeChain(Throwable failure) {
        var builder = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            builder.append(current.getClass().getSimpleName()).append(": ").append(current.getMessage()).append(" | ");
            if (builder.length() > 8192) break;
        }
        return builder.toString();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    /**
     * Replaces the sweep's durable input with one that counts reads. The inventory read is the first thing
     * a restart does, so a non-zero count means the second process got past the lock.
     */
    @Configuration(proxyBeanMethods = false)
    static class CountingInventory {
        @Bean @Primary
        StartupReaper countingStartupReaper(TaskRunRepository runs, RunJournal journal,
                                            ProcessSupervisor supervisor) {
            var facts = new TaskRunFacts(runs, journal);
            return new StartupReaper(new StartupReaper.RunFacts() {
                @Override public List<StartupReaper.StartedRun> started() {
                    inventoryReads.incrementAndGet();
                    return facts.started();
                }
                @Override public boolean recordStopped(UUID runId) { return facts.recordStopped(runId); }
                @Override public boolean interruptAtStartup(UUID runId) { return facts.interruptAtStartup(runId); }
            }, supervisor);
        }
    }
}
