package dev.agentsmaster.persistence.release;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Explicit operator migration entrypoint. validate/migrate only; never repair, clean, baseline or migrate down.
 * {@code validate} is a no-op check either way: at the target it validates checksums, and below the target
 * (with {@code --expected-from}) it dry-runs the forward path without writing anything.
 * Success prints exactly one frozen line; refusal prints to stderr and exits non-zero.
 */
public final class MigrationMaintenance {
    private static final Set<String> OPTIONS = Set.of("--db-config", "--expected-from", "--expected-to");
    private MigrationMaintenance() {}
    public static void run(String[] args) {
        try { execute(args); }
        catch (Exception failure) { System.err.println("Migration maintenance refused: " + describe(failure)); System.exit(1); }
    }
    static void execute(String[] args) throws Exception {
        if (args.length < 2 || !"--migrate".equals(args[0])) throw new IllegalArgumentException("Migration maintenance requires --migrate validate|migrate");
        String command = args[1];
        if (!command.equals("validate") && !command.equals("migrate")) throw new IllegalArgumentException("Rejected migration subcommand: " + command);
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 2; index < args.length; index += 2) {
            if (index + 1 >= args.length || !OPTIONS.contains(args[index]) || options.put(args[index], args[index + 1]) != null) throw new IllegalArgumentException("Invalid migration argument: " + args[index]);
        }
        DatabaseConfig config = DatabaseConfig.load(Path.of(required(options, "--db-config")));
        int expectedTo = version(required(options, "--expected-to"), "--expected-to");
        Integer expectedFrom = options.containsKey("--expected-from") ? version(options.get("--expected-from"), "--expected-from") : null;
        if (command.equals("migrate") && expectedFrom == null) throw new IllegalArgumentException("Migration maintenance requires --expected-from");
        try (Connection connection = connect(config)) {
            int current = currentVersion(connection, config.schema());
            int declared = expectedFrom == null ? expectedTo : expectedFrom;
            if (current != expectedTo && current != declared)
                throw new IllegalStateException("schema_version_mismatch expected=" + declared + " actual=" + current);
            Flyway migrations = flyway(config);
            // Resolve the executable's actual migration head before Flyway can create or change a schema.
            int resolvable = highestResolved(migrations);
            if (resolvable != expectedTo)
                throw new IllegalStateException("schema_version_mismatch expected=" + expectedTo + " actual=" + resolvable);
            if (command.equals("validate")) {
                // Post-migration check: the schema is already at the target.
                if (current == expectedTo) {
                    validateChecksums(migrations);
                    System.out.println("MIGRATION_VALIDATE_OK schema=" + config.schema() + " version=" + current);
                    return;
                }
                // Pre-migration dry run (used by deploy.sh preflight): the operator declares the
                // version the schema must be at now and the version the forward path must reach.
                // Nothing is written and no migration runs.
                // Pending migrations are expected here, so the strict validate would fail on them;
                // only the checksums of the already-applied migrations are meaningful pre-migration.
                validateAppliedChecksums(config);
                System.out.println("MIGRATION_VALIDATE_OK schema=" + config.schema() + " version=" + current);
                return;
            }
            if (current == expectedTo) {
                validateChecksums(migrations);
                System.out.println("MIGRATION_MIGRATE_OK schema=" + config.schema() + " from=" + current + " to=" + expectedTo);
                return;
            }
            migrations.migrate();
            int after = currentVersion(connection, config.schema());
            if (after != expectedTo) throw new IllegalStateException("schema_version_mismatch expected=" + expectedTo + " actual=" + after);
            System.out.println("MIGRATION_MIGRATE_OK schema=" + config.schema() + " from=" + expectedFrom + " to=" + after);
        }
    }
    private static int currentVersion(Connection connection, String schema) throws SQLException {
        if (!exists(connection, quote(schema) + ".flyway_schema_history")) return 0;
        long failed = longValue(connection, "select count(*) from " + quote(schema) + ".flyway_schema_history where success = false");
        if (failed != 0) throw new IllegalStateException("migration_failed schema=" + schema + " count=" + failed);
        String version = string(connection, "select max(cast(version as integer)) from " + quote(schema) + ".flyway_schema_history where success and version is not null");
        return version == null ? 0 : Integer.parseInt(version);
    }
    private static void validateChecksums(Flyway migrations) {
        try { migrations.validate(); }
        catch (FlywayValidateException failure) { throw new IllegalStateException("migration_checksum_mismatch " + oneLine(failure.getMessage()), failure); }
    }
    /**
     * Pre-migration check: the schema is intentionally behind the classpath, so pending migrations are
     * ignored. A checksum change on an already-applied migration, or an applied-but-unresolved one, still
     * fails. Never repairs anything.
     */
    private static void validateAppliedChecksums(DatabaseConfig config) {
        try {
            Flyway.configure()
                .dataSource(source(config))
                .schemas(config.schema()).defaultSchema(config.schema())
                .ignoreMigrationPatterns("*:pending")
                .load()
                .validate();
        } catch (FlywayValidateException failure) {
            throw new IllegalStateException("migration_checksum_mismatch " + oneLine(failure.getMessage()), failure);
        }
    }
    /** Highest version the classpath resources can resolve to; proves the forward path reaches expectedTo. */
    private static int highestResolved(Flyway migrations) {
        int highest = 0;
        for (var migration : migrations.info().all()) {
            if (migration.getVersion() != null && migration.getState().isResolved()) highest = Math.max(highest, Integer.parseInt(migration.getVersion().getVersion()));
        }
        return highest;
    }
    private static Flyway flyway(DatabaseConfig config) {
        return Flyway.configure().dataSource(source(config)).schemas(config.schema()).defaultSchema(config.schema()).load();
    }
    private static DriverManagerDataSource source(DatabaseConfig config) {
        var source = new DriverManagerDataSource();
        source.setUrl(config.url());
        source.setUsername(config.user());
        source.setPassword(config.password());
        source.setConnectionProperties(driverProperties(config));
        return source;
    }
    private static Connection connect(DatabaseConfig config) throws SQLException {
        var properties = driverProperties(config);
        properties.setProperty("user", config.user());
        properties.setProperty("password", config.password());
        return DriverManager.getConnection(config.url(), properties);
    }
    private static Properties driverProperties(DatabaseConfig config) {
        var properties = new Properties();
        properties.setProperty("currentSchema", config.schema());
        properties.setProperty("connectTimeout", "30");
        properties.setProperty("socketTimeout", "120");
        return properties;
    }
    private static boolean exists(Connection connection, String qualified) throws SQLException {
        try (var statement = connection.prepareStatement("select to_regclass(?)")) {
            statement.setString(1, qualified);
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getString(1) != null; }
        }
    }
    private static String string(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) { return result.next() ? result.getString(1) : null; }
    }
    private static long longValue(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) { result.next(); return result.getLong(1); }
    }
    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Invalid migration argument: " + key);
        return value;
    }
    private static int version(String value, String key) {
        try { return Integer.parseInt(value); } catch (NumberFormatException failure) { throw new IllegalArgumentException("Invalid migration argument: " + key); }
    }
    private static String quote(String schema) { return "\"" + schema.replace("\"", "\"\"") + "\""; }
    private static String describe(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
    private static String oneLine(String message) { return message == null ? "" : message.replace('\n', ' ').replace('\r', ' '); }
}
