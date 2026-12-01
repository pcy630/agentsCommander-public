package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.SchemaReady;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Container liveness and readiness (R6), separate from {@code /api/health} on purpose: the smoke test
 * reads the public probe, while an orchestrator needs an answer that also covers the database, the
 * schema and the volumes.
 *
 * <p><b>Liveness</b> is the process: if this method returns, the JVM serves HTTP. It touches nothing
 * else, so a database outage never causes a restart loop and never hides a live process.
 *
 * <p><b>Readiness</b> answers "may this deployment serve traffic now": the database accepts a
 * connection, the connected schema is still at the version the startup gate accepted, and the
 * directories the product writes into are writable. Each failure returns 503 with one machine
 * readable code and no detail: {@code database_unavailable}, {@code schema_missing},
 * {@code schema_unavailable}, {@code schema_version_mismatch}, {@code storage_missing},
 * {@code storage_read_only} or {@code probe_failed}. Nothing in the body names a host, a user or a
 * secret.
 *
 * <p>Two facts are reported but never affect the status code, because neither is a reason to stop
 * serving: {@code registered} is the execution registration state ({@code not-applicable} outside a
 * container, {@code unknown} when the gate cannot be read) and {@code cliConfigured} is whether any
 * agent CLI keeps state in the mounted CLI home. Neither logs in, calls a model, or throws: setup and
 * login stay available on an unregistered installation, and a probe that could turn a working console
 * into a 500 would be worse than the condition it reports.
 *
 * <p>Both routes are exempt from authentication in {@link SecurityConfiguration#isHealthProbe}: they
 * carry no session, and they expose no business data.
 */
@RestController
public class ContainerHealthController {

    private final Checks checks;
    private final int schemaVersion;
    private final Supplier<String> registered;
    private final Supplier<Boolean> cliConfigured;

    /**
     * Production wiring: the container's own facts, and the two directory sets derived from the
     * deployment root that PID1 was started with.
     */
    @Autowired
    ContainerHealthController(DataSource source, SchemaReady schema, ContainerRuntimeContext runtime,
            @Value("${agentsmaster.deployment.dir:}") String deploymentDirectory) {
        this(new Checks(source, schema, probeDirectories(deploymentDirectory)),
            schema.expectedVersion(), runtime::registrationState,
            () -> cliConfigured(cliStateDirectories(deploymentDirectory)));
    }

    /** Every input is a seam, so the decisions are testable without a database or a container. */
    ContainerHealthController(Checks checks, int schemaVersion, Supplier<String> registered,
            Supplier<Boolean> cliConfigured) {
        this.checks = checks;
        this.schemaVersion = schemaVersion;
        this.registered = registered;
        this.cliConfigured = cliConfigured;
    }

    /** The process is alive; nothing else is asserted here. */
    @GetMapping("/internal/health/live")
    public Map<String, Object> live() {
        var body = new LinkedHashMap<String, Object>();
        body.put("status", "live");
        return body;
    }

    /** Ready to serve, or 503 with the first failing reason in probe order. */
    @GetMapping("/internal/health/ready")
    public ResponseEntity<Map<String, Object>> ready() {
        String failure;
        try {
            failure = checks.failure();
        } catch (RuntimeException unexpected) {
            // A probe must never turn a diagnosable condition into an unhandled 500.
            failure = "probe_failed";
        }
        var body = new LinkedHashMap<String, Object>();
        body.put("status", failure == null ? "ready" : "not-ready");
        if (failure != null) body.put("reason", failure);
        body.put("schemaVersion", schemaVersion);
        body.put("registered", registeredValue());
        body.put("cliConfigured", cliConfiguredValue());
        return ResponseEntity.status(failure == null ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
            .body(body);
    }

    private String registeredValue() {
        try {
            String value = registered.get();
            return value == null || value.isBlank() ? "unknown" : value;
        } catch (RuntimeException unreadable) {
            return "unknown";
        }
    }

    private boolean cliConfiguredValue() {
        try {
            return Boolean.TRUE.equals(cliConfigured.get());
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** The three ordered checks readiness needs, each returning a reason or null. */
    static final class Checks {
        private final DataSource source;
        private final SchemaReady schemaReady;
        private final List<Path> directories;

        Checks(DataSource source, SchemaReady schema, List<Path> directories) {
            this.source = source;
            this.schemaReady = schema;
            this.directories = List.copyOf(directories);
        }

        String failure() {
            String database = database(source);
            if (database != null) return database;
            String schema = schema(source, schemaReady.expectedVersion());
            if (schema != null) return schema;
            return storage(directories);
        }
    }

    /** One connection, validated by the driver, with a short bound so a hung server is a 503. */
    static String database(DataSource source) {
        try (Connection connection = source.getConnection()) {
            return connection.isValid(2) ? null : "database_unavailable";
        } catch (SQLException | RuntimeException unavailable) {
            return "database_unavailable";
        }
    }

    /**
     * The schema head of the connected schema must still be the accepted version. This is the light
     * half of {@code ReleaseSchemaGate}: one read of the history table, no Flyway resolution and
     * certainly no DDL, because a readiness probe runs every few seconds and must never migrate.
     */
    static String schema(DataSource source, int expected) {
        try (Connection connection = source.getConnection()) {
            String name = currentSchema(connection);
            if (name == null || name.isBlank()) return "schema_missing";
            try (Statement statement = connection.createStatement();
                    ResultSet head = statement.executeQuery(
                        "select coalesce(max(version::int), 0) from " + quote(name)
                            + ".flyway_schema_history where success")) {
                if (!head.next()) return "schema_missing";
                return head.getInt(1) == expected ? null : "schema_version_mismatch";
            }
        } catch (SQLException unavailable) {
            // 42P01 undefined_table, 3F000 invalid_schema_name: the gate's history is not there.
            String state = unavailable.getSQLState();
            return "42P01".equals(state) || "3F000".equals(state)
                ? "schema_missing" : "schema_unavailable";
        } catch (RuntimeException unavailable) {
            return "schema_unavailable";
        }
    }

    /**
     * Every configured directory must exist and accept a byte. A permission bit is not proof: a
     * read-only bind mount and a full disk both keep the mode but refuse the write, so the probe
     * creates and removes one small file. Nothing is left behind, and no failure is fatal here.
     */
    static String storage(List<Path> directories) {
        for (Path directory : directories) {
            if (directory == null || !Files.isDirectory(directory)) return "storage_missing";
            Path probe = null;
            try {
                probe = Files.createTempFile(directory, ".health-", ".probe");
            } catch (IOException | RuntimeException refused) {
                return "storage_read_only";
            } finally {
                if (probe != null) {
                    try {
                        Files.deleteIfExists(probe);
                    } catch (IOException ignored) {
                        // The next probe overwrites nothing: a leftover dotfile is harmless.
                    }
                }
            }
        }
        return null;
    }

    /**
     * The directories the product writes into on this volume, from the deployment root, never a
     * hard-coded container path. `projects` is excluded on purpose: a probe file in the directory
     * the importer scans would be visible to it, and the other three share its volume.
     */
    static List<Path> probeDirectories(String deploymentDirectory) {
        if (deploymentDirectory == null || deploymentDirectory.isBlank()) return List.of();
        Path root = Path.of(deploymentDirectory).toAbsolutePath().normalize();
        return List.of(root.resolve("logs"), root.resolve("live"), root.resolve("attachments"));
    }

    /** Where the agent CLIs keep their own state, under the mounted CLI home. */
    static List<Path> cliStateDirectories(String deploymentDirectory) {
        if (deploymentDirectory == null || deploymentDirectory.isBlank()) return List.of();
        Path home = Path.of(deploymentDirectory).toAbsolutePath().normalize().resolve("cli-home");
        // A native state directory is only an existence fact: it can be created by hand, so it is never read,
        // and it says nothing about authentication, credentials, or whether the CLI ever started here.
        return List.of(home.resolve(".codex"), home.resolve(".codebuddy"), home.resolve(".dsh"));
    }

    /** A boolean and nothing else: which CLI is configured is not a deployment-level fact. */
    static boolean cliConfigured(List<Path> candidates) {
        for (Path candidate : candidates) {
            try {
                if (Files.isDirectory(candidate)) return true;
            } catch (RuntimeException unreadable) {
                // An unreadable candidate is "not configured", never an error.
            }
        }
        return false;
    }

    private static String currentSchema(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("select current_schema()")) {
            return result.next() ? result.getString(1) : null;
        }
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
