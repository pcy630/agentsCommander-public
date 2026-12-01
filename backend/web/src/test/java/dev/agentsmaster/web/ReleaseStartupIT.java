package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.SchemaReady;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The startup gate proof, moved from the retired runner application to the single entry (T1.1):
 * a fully migrated schema boots {@link AgentWorkbenchApplication} and adds no relations, while an older schema
 * fails the same boot with {@code schema_version_mismatch}. The console must never create tables.
 *
 * <p>Since T1.10 the assembly needs no stubbing: the process supervisor is the local one on a
 * workstation, nothing is launched until a run is queued, and the startup sweep reads an empty
 * {@code task_run}. The context therefore boots exactly as production would.
 */
class ReleaseStartupIT {
    static String url, user, password;
    static JdbcTemplate admin;
    static final List<String> schemas = new ArrayList<>();
    @TempDir Path authDir;
    /**
     * Every resident context needs a stable deployment root (R03); a test passes its own temporary one,
     * which is also what keeps one test boot from locking another out.
     */
    @TempDir Path deploymentDir;

    @BeforeAll static void database() {
        url = required("AGENTSMASTER_TEST_JDBC_URL");
        user = required("AGENTSMASTER_TEST_JDBC_USER");
        password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
    }

    @AfterAll static void cleanup() { for (String schema : schemas) admin.execute("drop schema " + schema + " cascade"); }

    private static String createSchema(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + name);
        schemas.add(name);
        return name;
    }

    private static DriverManagerDataSource source(String schema) {
        return new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
    }

    private static int migrate(DriverManagerDataSource source, String schema, String target) {
        var configuration = Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema);
        if (target != null) configuration = configuration.target(target);
        return Integer.parseInt(configuration.load().migrate().targetSchemaVersion);
    }

    private static List<String> relations(DriverManagerDataSource source, String schema) {
        return new JdbcTemplate(source).queryForList("select relname from pg_class where relnamespace = ?::regnamespace order by 1", String.class, schema);
    }

    private Path authKey() {
        try {
            if(Files.getFileStore(authDir).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(authDir,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            else Files.getFileAttributeView(authDir,java.nio.file.attribute.AclFileAttributeView.class)
                .setAcl(AuthenticationKeyFileTest.privateAcl(authDir));
            Path key = Files.createTempFile(authDir, "auth-key-", ".bin",AuthenticationKeyFileTest.privateAttributes(authDir));
            Files.write(key, java.security.SecureRandom.getSeed(32));
            return key;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private ConfigurableApplicationContext boot(String schema) {
        var dataSource = source(schema);
        var app = AgentWorkbenchApplication.application();
        app.setDefaultProperties(Map.of("spring.datasource.url", dataSource.getUrl(), "spring.datasource.username", user,
            "spring.datasource.password", password, "agentsmaster.runner.max-active-tasks", "1",
            // A workstation has no user manager; the local supervisor is the shipped development path.
            "agentsmaster.process.supervisor", "local",
            // The lock lives in a stable deployment root; this suite supplies its own temporary one.
            "agentsmaster.deployment.dir", deploymentDir.resolve("root").toString(),
            "agentsmaster.auth.origin", "https://localhost:54443", "agentsmaster.auth.key-file", authKey().toString(),
            "spring.main.banner-mode", "off"));
        // An ephemeral port: this suite proves the assembly boots, not which port it serves. Pinning a fixed
        // port made it fail on any machine where that port happened to be taken by an unrelated process.
        return app.run("--server.port=0");
    }

    @Test void releaseSchemaBootsTheGateWithoutAddingRelations() {
        String schema = createSchema("f9boot_current");
        var dataSource = source(schema);
        int migratedVersion = migrate(dataSource, schema, null);
        var before = relations(dataSource, schema);
        ConfigurableApplicationContext context = null;
        try {
            context = boot(schema);
            assertEquals(migratedVersion, context.getBean(SchemaReady.class).expectedVersion());
            assertTrue(context.containsBean("dispatcherServlet"), "the single entry must serve HTTP");
        } finally {
            if (context != null) context.close();
        }
        assertEquals(before, relations(dataSource, schema), "normal startup must not run any DDL");
    }

    @Test void v9SchemaFailsTheSameBoot() {
        String schema = createSchema("f9boot_v9");
        migrate(source(schema), schema, "9");
        var failure = assertThrows(Exception.class, () -> boot(schema));
        assertTrue(causeChain(failure).contains("schema_version_mismatch"), causeChain(failure));
    }

    @Test void v14SchemaFailsTheSameBoot() {
        String schema = createSchema("f9boot_v14");
        migrate(source(schema), schema, "14");
        var failure = assertThrows(Exception.class, () -> boot(schema));
        assertTrue(causeChain(failure).contains("schema_version_mismatch"), causeChain(failure));
    }

    private static String causeChain(Throwable failure) {
        var builder = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            builder.append(current.getClass().getSimpleName()).append(": ").append(current.getMessage()).append(" | ");
            if (builder.length() > 8192) break;
        }
        return builder.toString();
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}
