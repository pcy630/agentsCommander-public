package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.persistence.release.SchemaReady;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * R6: liveness and readiness must be answerable by an orchestrator, must not need a console session,
 * and must report a stable reason instead of an unhandled error. No database and no Spring context is
 * needed here: the controller's decisions are seams, and the production checks are driven through a
 * JDBC connection that answers exactly the queries readiness makes.
 */
class ContainerHealthControllerTest {
    private static final int SCHEMA = 32;

    @Test
    void liveAnswersWithoutTouchingTheDatabaseOrTheRegistrationState() {
        var controller = new ContainerHealthController(
            new ContainerHealthController.Checks(unusable(), new SchemaReady(SCHEMA), List.of()),
            SCHEMA, () -> { throw new AssertionError("liveness must not read the gate"); },
            () -> { throw new AssertionError("liveness must not read the CLI home"); });
        assertEquals(Map.of("status", "live"), controller.live());
    }

    @Test
    void readyRefusesWithAStableReasonWhenTheDatabaseIsUnavailable() {
        var first = ready(refusing(), List.of(), "committed", true);
        assertEquals(503, first.getStatusCode().value());
        assertEquals("not-ready", first.getBody().get("status"));
        assertEquals("database_unavailable", first.getBody().get("reason"));
        var second = ready(refusing(), List.of(), "committed", true);
        assertEquals(first.getBody().get("reason"), second.getBody().get("reason"),
            "a retried probe must report the same machine code");
    }

    @Test
    void readyRefusesWhenTheDriverRejectsTheConnection() {
        var response = ready(dataSource(connection(null, null, null, false)), List.of(), "committed", true);
        assertEquals(503, response.getStatusCode().value());
        assertEquals("database_unavailable", response.getBody().get("reason"));
    }

    @Test
    void readyRefusesWhenTheSchemaHistoryIsMissing() {
        var response = ready(dataSource(connection("am", null, "42P01", true)), List.of(),
            "committed", true);
        assertEquals(503, response.getStatusCode().value());
        assertEquals("schema_missing", response.getBody().get("reason"));
    }

    @Test
    void readyRefusesWhenTheSchemaVersionDriftsFromTheAcceptedOne() {
        var response = ready(dataSource(connection("am", "31", null, true)), List.of(),
            "unregistered", false);
        assertEquals(503, response.getStatusCode().value());
        assertEquals("schema_version_mismatch", response.getBody().get("reason"));
        assertEquals(SCHEMA, response.getBody().get("schemaVersion"),
            "the accepted version is reported even when the database disagrees");
    }

    @Test
    void readyRefusesWhenARequiredVolumeIsNotThere() {
        var response = ready(dataSource(connection("am", "32", null, true)),
            List.of(Path.of("target", "definitely-not-a-directory")), "committed", true);
        assertEquals(503, response.getStatusCode().value());
        assertEquals("storage_missing", response.getBody().get("reason"));
    }

    @Test
    void storageIsProvenByAWriteAndLeavesNothingBehind(@TempDir Path root) throws Exception {
        assertNull(ContainerHealthController.storage(List.of(root)));
        try (var entries = Files.list(root)) {
            assertEquals(0, entries.count(), "a readiness probe must not leave files in the volume");
        }
    }

    @Test
    void readyReportsEverythingWhenTheDeploymentIsUsable(@TempDir Path root) throws Exception {
        deployment(root);
        Files.createDirectories(root.resolve("cli-home").resolve(".codex"));
        var response = ready(dataSource(connection("am", "32", null, true)),
            ContainerHealthController.probeDirectories(root.toString()), "committed", true);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("ready", response.getBody().get("status"));
        assertFalse(response.getBody().containsKey("reason"));
        assertEquals(SCHEMA, response.getBody().get("schemaVersion"));
        assertEquals("committed", response.getBody().get("registered"));
        assertEquals(true, response.getBody().get("cliConfigured"));
    }

    @Test
    void readyNeverFailsBecauseTheExecutionOrCliStateIsMissing(@TempDir Path root) throws Exception {
        deployment(root);
        var response = ready(dataSource(connection("am", "32", null, true)),
            ContainerHealthController.probeDirectories(root.toString()),
            ContainerRuntimeContext.disabled().registrationState(),
            ContainerHealthController.cliConfigured(
                ContainerHealthController.cliStateDirectories(root.toString())));
        assertEquals(200, response.getStatusCode().value(),
            "an unregistered installation still serves setup and login");
        assertEquals("not-applicable", response.getBody().get("registered"));
        assertEquals(false, response.getBody().get("cliConfigured"));
    }

    @Test
    void readyReportsNotApplicableWhenTheContextIsReachableButDisabled(@TempDir Path root) throws Exception {
        deployment(root);
        var response = ready(dataSource(connection("am", "32", null, true)),
            ContainerHealthController.probeDirectories(root.toString()), "not-applicable", false);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("not-applicable", response.getBody().get("registered"));
    }

    @Test
    void readySurvivesARegistrationProbeThatThrows() {
        var response = ready(dataSource(connection("am", "32", null, true)), List.of(),
            () -> { throw new IllegalStateException("gate unavailable"); }, () -> true);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("unknown", response.getBody().get("registered"));
    }

    @Test
    void bothProbesArePublicRoutesThatTakeNoSession() throws Exception {
        for (String name : List.of("live", "ready")) {
            Method method = ContainerHealthController.class.getMethod(name);
            assertEquals(0, method.getParameterCount(), name + " must not take a session or a principal");
            assertArrayEquals(new String[] {"/internal/health/" + name},
                method.getAnnotation(GetMapping.class).value(), name);
            assertTrue(SecurityConfiguration.isHealthProbe("/internal/health/" + name),
                name + " must be exempt from the authentication boundary");
        }
        assertFalse(SecurityConfiguration.isHealthProbe("/internal/health"));
        assertFalse(SecurityConfiguration.isHealthProbe("/api/queue"));
    }

    @Test
    void theProbedDirectoriesComeFromTheDeploymentRoot(@TempDir Path root) {
        assertEquals(List.of(root.resolve("logs"), root.resolve("live"), root.resolve("attachments")),
            ContainerHealthController.probeDirectories(root.toString()),
            "no container path may be hard-coded in the probe");
        assertTrue(ContainerHealthController.probeDirectories("").isEmpty());
    }

    /** A mount holding only a native CLI state directory is reported, and needs no credential to be read. */
    @Test void nativeStateDirectoriesAreReportedWithoutCredentials(@TempDir Path root) throws Exception {
        for (String name : List.of(".dsh", ".codex", ".codebuddy")) {
            Path mount = root.resolve("mount-" + name.substring(1));
            deployment(mount);
            Files.createDirectories(mount.resolve("cli-home").resolve(name));
            assertFalse(Files.exists(mount.resolve("cli-home").resolve(name).resolve(".credentials.yaml")),
                "the state directory alone must be enough; no credential is created or read here");

            var response = readyFromHome(mount);
            assertEquals(200, response.getStatusCode().value());
            assertEquals(Boolean.TRUE, response.getBody().get("cliConfigured"),
                "only " + name + " exists under this mount, so nothing else can make this true");
        }
    }

    /** A shared agents root or a regular file named .dsh is not a native state directory. */
    @Test void absenceSharedAgentsAndRegularDshFileDoNotConfigureTheCli(@TempDir Path root) throws Exception {
        deployment(root);
        assertEquals(Boolean.FALSE, readyFromHome(root).getBody().get("cliConfigured"),
            "an empty cli-home configures nothing");

        Files.createDirectories(root.resolve("cli-home").resolve(".agents"));
        var sharedOnly = readyFromHome(root);
        assertEquals(200, sharedOnly.getStatusCode().value());
        assertEquals(Boolean.FALSE, sharedOnly.getBody().get("cliConfigured"),
            "the shared agents root is not a provider state directory");

        Files.writeString(root.resolve("cli-home").resolve(".dsh"), "synthetic ordinary file");
        var regularFile = readyFromHome(root);
        assertEquals(200, regularFile.getStatusCode().value());
        assertEquals(Boolean.FALSE, regularFile.getBody().get("cliConfigured"),
            "a regular file is not a directory");
    }

    /** Candidates come from the supplied mount only: never from an unspecified or host root. */
    @Test void cliCandidatesAreDerivedOnlyFromTheDeploymentRoot(@TempDir Path root) {
        Path home = root.toAbsolutePath().normalize().resolve("cli-home");
        List<Path> derived = ContainerHealthController.cliStateDirectories(
            root.resolve("unused").resolve("..").toString());
        assertEquals(List.of(home.resolve(".codex"), home.resolve(".codebuddy"), home.resolve(".dsh")),
            derived, "an unnormalised mount resolves to the same three candidates");

        for (String unset : new String[] {null, "", "   "}) {
            assertTrue(ContainerHealthController.cliStateDirectories(unset).isEmpty(),
                "an unset mount names no directory at all");
            assertFalse(ContainerHealthController.cliConfigured(
                ContainerHealthController.cliStateDirectories(unset)),
                "and therefore configures no CLI, without falling back to a host home");
        }
    }

    /** The real state-directory and signal suppliers, so readiness is wired, not hand-passed. */
    private static ResponseEntity<Map<String, Object>> readyFromHome(Path root) throws Exception {
        return ready(dataSource(connection("am", "32", null, true)),
            ContainerHealthController.probeDirectories(root.toString()),
            () -> "committed",
            () -> ContainerHealthController.cliConfigured(
                ContainerHealthController.cliStateDirectories(root.toString())));
    }

    // ------------------------------------------------------------------------------------------
    // Fixtures: a DataSource that answers exactly the readiness queries.
    // ------------------------------------------------------------------------------------------

    /** The three directories a mounted data volume always has. */
    private static void deployment(Path root) throws Exception {
        for (String name : List.of("logs", "live", "attachments", "cli-home")) {
            Files.createDirectories(root.resolve(name));
        }
    }

    private static ResponseEntity<Map<String, Object>> ready(DataSource source, List<Path> directories,
            String registered, boolean cliConfigured) {
        return ready(source, directories, () -> registered, () -> cliConfigured);
    }

    private static ResponseEntity<Map<String, Object>> ready(DataSource source, List<Path> directories,
            Supplier<String> registered, Supplier<Boolean> cliConfigured) {
        var controller = new ContainerHealthController(
            new ContainerHealthController.Checks(source, new SchemaReady(SCHEMA), directories),
            SCHEMA, registered, cliConfigured);
        return controller.ready();
    }

    /** Any attempt to reach the database fails the test rather than returning a value. */
    private static DataSource unusable() {
        return source(() -> { throw new AssertionError("this probe must not open a connection"); });
    }

    /** A database that is down: the pool cannot hand out a connection. */
    private static DataSource refusing() {
        return source(() -> { throw new SQLException("connection refused", "08001"); });
    }

    private static DataSource dataSource(Connection connection) {
        return source(() -> connection);
    }

    private static DataSource source(ConnectionFactory factory) {
        return new AbstractDataSource() {
            @Override public Connection getConnection() throws SQLException { return factory.open(); }

            @Override public Connection getConnection(String username, String password)
                    throws SQLException {
                return factory.open();
            }
        };
    }

    @FunctionalInterface
    private interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    private static Connection connection(String schema, String head, String failureState,
            boolean valid) {
        return (Connection) Proxy.newProxyInstance(
            ContainerHealthControllerTest.class.getClassLoader(), new Class<?>[] {Connection.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "isValid" -> valid;
                case "createStatement" -> statement(schema, head, failureState);
                case "close" -> null;
                case "toString" -> "readiness-connection";
                case "hashCode" -> 0;
                case "equals" -> proxy == args[0];
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    private static Statement statement(String schema, String head, String failureState) {
        return (Statement) Proxy.newProxyInstance(
            ContainerHealthControllerTest.class.getClassLoader(), new Class<?>[] {Statement.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "executeQuery" -> resultSet(answer((String) args[0], schema, head, failureState));
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    /** The two queries readiness is allowed to make; anything else is a bug in the probe. */
    private static String answer(String sql, String schema, String head, String failureState)
            throws SQLException {
        if (sql.contains("current_schema")) return schema;
        if (sql.contains("flyway_schema_history")) {
            if (failureState != null) {
                throw new SQLException("relation does not exist", failureState);
            }
            return head;
        }
        throw new IllegalStateException("unexpected readiness query: " + sql);
    }

    private static ResultSet resultSet(String value) {
        var consumed = new AtomicInteger();
        return (ResultSet) Proxy.newProxyInstance(
            ContainerHealthControllerTest.class.getClassLoader(), new Class<?>[] {ResultSet.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "next" -> consumed.incrementAndGet() == 1;
                case "getString" -> value;
                case "getInt" -> Integer.parseInt(value);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }
}
