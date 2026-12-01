package dev.agentsmaster.persistence.release;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.exception.FlywayValidateException;

/**
 * Read-only startup gate. Refuses a missing history table, a failed row, an applied/resource version
 * mismatch, a wrong highest version, or a checksum drift. Never creates the history table and never
 * runs migrate/clean/repair/baseline.
 */
public final class ReleaseSchemaGate {
    private ReleaseSchemaGate() {}
    public static void verify(DataSource source, int expectedVersion) {
        try (Connection connection = source.getConnection()) {
            verify(connection, source, expectedVersion);
        } catch (FlywayValidateException failure) {
            throw new IllegalStateException(checksumCode(failure.getMessage()) + " " + oneLine(failure.getMessage()), failure);
        } catch (SQLException failure) {
            throw new IllegalStateException("schema_gate_unavailable", failure);
        }
    }
    private static void verify(Connection connection, DataSource source, int expectedVersion) throws SQLException {
        connection.setReadOnly(true);
        String schema = string(connection, "select current_schema()");
        if (schema == null || schema.isBlank()) throw new IllegalStateException("schema_current_missing");
        // Present the schema-qualified history before any other query; to_regclass never creates.
        if (!exists(connection, quote(schema) + ".flyway_schema_history")) throw new IllegalStateException("schema_history_missing schema=" + schema);
        long failed = longValue(connection, "select count(*) from " + quote(schema) + ".flyway_schema_history where success = false");
        if (failed != 0) throw new IllegalStateException("migration_failed schema=" + schema + " count=" + failed);
        Set<Integer> applied = versions(connection, schema);
        int highest = applied.isEmpty() ? 0 : Collections.max(applied);
        if (highest != expectedVersion) throw new IllegalStateException("schema_version_mismatch expected=" + expectedVersion + " actual=" + highest);
        Flyway flyway = Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load();
        Set<Integer> resolved = new TreeSet<>();
        for (MigrationInfo migration : flyway.info().all()) {
            if (migration.getVersion() != null && migration.getState().isResolved()) resolved.add(Integer.parseInt(migration.getVersion().getVersion()));
        }
        if (!applied.equals(resolved)) throw new IllegalStateException("schema_version_set_mismatch schema=" + schema + " applied=" + applied + " resolved=" + resolved);
        flyway.validate();
    }
    private static Set<Integer> versions(Connection connection, String schema) throws SQLException {
        var versions = new TreeSet<Integer>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("select version from " + quote(schema) + ".flyway_schema_history where success and version is not null")) {
            while (result.next()) versions.add(Integer.parseInt(result.getString(1)));
        }
        return versions;
    }
    private static boolean exists(Connection connection, String qualified) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select to_regclass(?)")) {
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
    private static String checksumCode(String message) {
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (lower.contains("checksum")) return "migration_checksum_mismatch";
        if (lower.contains("missing") || lower.contains("not resolved") || lower.contains("not available")) return "migration_missing";
        return "migration_validation_failed";
    }
    private static String quote(String schema) { return "\"" + schema.replace("\"", "\"\"") + "\""; }
    private static String oneLine(String message) { return message == null ? "" : message.replace('\n', ' ').replace('\r', ' '); }
}
