package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The formal administrator entry on a database that has no legacy agent identity rows: the account,
 * its ten recovery codes and a later password/TOTP login must work without any sessions/agents tuple.
 */
class AdministratorBootstrapIT {
    private static final String PASSWORD = "bootstrap-it-long-password";
    private static final String SEED = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    /** RFC 6238 SHA-1 seed above at 1970-01-01T00:00:59Z (counter 1). */
    private static final String TOTP_CODE = "287082";
    private static final List<String> LEGACY_TABLES =
            List.of("sessions", "agents", "workspaces", "workspace_copies", "state_namespaces");

    static JdbcTemplate admin, jdbc;
    static String schema;
    static DriverManagerDataSource source;
    static TotpService totp;
    static TransactionTemplate tx;
    static Path key;
    UUID actor;

    @BeforeAll static void database() throws Exception {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"),
                password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        schema = "task_d01_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        key = Files.createTempFile("console-auth-key-", ".bin");
        Files.write(key, TotpService.random(32));
        if (Files.getFileStore(key).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(key, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
        totp = new TotpService(key, Clock.fixed(Instant.ofEpochSecond(59), ZoneOffset.UTC));
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @AfterAll static void clean() throws Exception {
        if (schema != null) admin.execute("drop schema " + schema + " cascade");
        if (key != null) Files.deleteIfExists(key);
    }

    @BeforeEach void reset() {
        jdbc.update("delete from console_recovery_codes");
        jdbc.update("delete from console_administrator");
        jdbc.update("delete from console_login_limits");
        actor = UUID.randomUUID();
    }

    @AfterEach void removeForcedFailure() {
        jdbc.execute("drop trigger if exists fail_recovery on console_recovery_codes");
        jdbc.execute("drop function if exists fail_recovery()");
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }

    private AdministratorBootstrap bootstrap() { return new AdministratorBootstrap(source, totp); }

    private int count(String table) { return jdbc.queryForObject("select count(*) from " + table, Integer.class); }

    @Test void bootstrapNeedsNoLegacyIdentityRows() {
        for (String table : LEGACY_TABLES) assertEquals(0, count(table), table);

        var result = bootstrap().create(actor, PASSWORD.toCharArray(), SEED);

        assertEquals(actor, result.actorId());
        assertEquals(10, result.recoveryCodes().size());
        assertEquals(10, new HashSet<>(result.recoveryCodes()).size());
        for (String code : result.recoveryCodes()) assertTrue(code.matches("[A-Za-z0-9_-]{32,128}"), code);

        assertEquals(1, count("console_administrator"));
        var stored = jdbc.queryForMap("select actor_id, password_hash, totp_ciphertext from console_administrator");
        assertEquals(actor, stored.get("actor_id"));
        assertTrue(TotpService.passwordMatches(PASSWORD.toCharArray(), (String) stored.get("password_hash")));
        assertNotEquals(SEED, stored.get("totp_ciphertext"));

        assertEquals(10, count("console_recovery_codes"));
        assertEquals(10, jdbc.queryForObject("select count(*) from console_recovery_codes where used_at is null", Integer.class));
        var storedHashes = new HashSet<>(jdbc.queryForList("select code_hash from console_recovery_codes", String.class));
        var offeredHashes = new HashSet<>(result.recoveryCodes().stream().map(TotpService::recoveryHash).toList());
        assertEquals(offeredHashes, storedHashes);

        assertEquals(actor, new AuthenticationStore(jdbc, tx, totp)
                .authenticate(PASSWORD, TOTP_CODE, null, "bootstrap-it"));
        for (String table : LEGACY_TABLES) assertEquals(0, count(table), table);
    }

    @Test void secondBootstrapLeavesAccountAndRecoveryCodesUnchanged() {
        var first = bootstrap().create(actor, PASSWORD.toCharArray(), SEED);
        var account = jdbc.queryForMap("select actor_id, password_hash, totp_ciphertext, last_totp_counter from console_administrator");
        var codes = jdbc.queryForList("select code_hash from console_recovery_codes order by code_hash", String.class);

        assertThrows(IllegalStateException.class,
                () -> bootstrap().create(UUID.randomUUID(), "different-bootstrap-password".toCharArray(), SEED));

        assertEquals(1, count("console_administrator"));
        assertEquals(account, jdbc.queryForMap("select actor_id, password_hash, totp_ciphertext, last_totp_counter from console_administrator"));
        assertEquals(codes, jdbc.queryForList("select code_hash from console_recovery_codes order by code_hash", String.class));
        assertEquals(codes, first.recoveryCodes().stream().map(TotpService::recoveryHash).sorted().toList());
    }

    @Test void failedRecoveryCodeInsertRollsBackAdministrator() {
        jdbc.execute("create function fail_recovery() returns trigger language plpgsql as $f$ begin raise exception 'forced recovery failure'; end $f$");
        jdbc.execute("create trigger fail_recovery before insert on console_recovery_codes for each row execute function fail_recovery()");

        assertThrows(DataAccessException.class, () -> bootstrap().create(actor, PASSWORD.toCharArray(), SEED));

        assertEquals(0, count("console_administrator"));
        assertEquals(0, count("console_recovery_codes"));
    }
}
