package dev.agentsmaster.runner.workflow.testkit;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Test-only preflight for the workflow E2 database.
 *
 * <p>It refuses to run against an implicit production-looking target. The check is deliberately
 * conservative: an explicit database allowlist is required, a loopback host is the default, and the
 * default PostgreSQL superuser names are refused. Remote hosts are accepted only when both an explicit
 * remote flag and a host allowlist are present.
 *
 * <p>{@link #preflight(Map)} never opens a connection and never prints a password. {@link
 * #verifyConnected(Connection, Target)} is the second half for E2: after connecting it checks
 * current_database/current_user/usesuper and the repository's PG 18.6 convention. It is not run by the
 * E1 self-check, because this batch must not start or connect to a test database.
 */
public final class DedicatedDatabaseGuard {

    public static final String URL_ENV = "AGENTSMASTER_TEST_JDBC_URL";
    public static final String USER_ENV = "AGENTSMASTER_TEST_JDBC_USER";
    public static final String PASSWORD_ENV = "AGENTSMASTER_TEST_JDBC_PASSWORD";
    public static final String ALLOWED_DATABASES_ENV = "AGENTSMASTER_TEST_JDBC_ALLOWED_DATABASES";
    public static final String ALLOW_REMOTE_ENV = "AGENTSMASTER_TEST_JDBC_ALLOW_REMOTE";
    public static final String ALLOWED_HOSTS_ENV = "AGENTSMASTER_TEST_JDBC_ALLOWED_HOSTS";
    public static final String PG_VERSION_ENV = "AGENTSMASTER_TEST_PG_VERSION";
    public static final String DEFAULT_PG_VERSION = "180006";

    private static final Set<String> SYSTEM_DATABASES =
        Set.of("postgres", "template0", "template1");
    private static final Set<String> SUPERUSER_NAMES =
        Set.of("postgres", "root");

    private DedicatedDatabaseGuard() { }

    public record Target(String host, int port, String database, String user) {
        public Target {
            Objects.requireNonNull(host, "host");
            Objects.requireNonNull(database, "database");
            Objects.requireNonNull(user, "user");
            if (port < 1 || port > 65_535) throw new IllegalArgumentException("port out of range");
        }

        /** No userinfo, query, password or other credential-bearing suffix. */
        public String redacted() {
            return "jdbc:postgresql://" + host + ":" + port + "/" + database;
        }
    }

    public record Verdict(boolean allowed, String reason, String redactedTarget) {
        public static Verdict deny(String reason, String redactedTarget) {
            return new Verdict(false, reason, redactedTarget);
        }

        public static Verdict allow(String redactedTarget) {
            return new Verdict(true, "dedicated database preflight accepted", redactedTarget);
        }
    }

    public static final class GuardViolation extends IllegalStateException {
        public GuardViolation(String message) { super(message); }
    }

    /** Static check from environment values; no connection, no credential output. */
    public static Verdict preflight(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        String url = text(env.get(URL_ENV));
        String user = text(env.get(USER_ENV));
        String password = text(env.get(PASSWORD_ENV));
        if (url == null) return Verdict.deny(URL_ENV + " is not set", "<unset>");
        Target parsed;
        try {
            parsed = parse(url, user);
        } catch (IllegalArgumentException invalid) {
            return Verdict.deny(invalid.getMessage(), "<unparseable>");
        }
        if (user == null) return Verdict.deny(USER_ENV + " is not set", parsed.redacted());
        if (password == null) return Verdict.deny(PASSWORD_ENV + " is not set", parsed.redacted());
        if (SYSTEM_DATABASES.contains(parsed.database().toLowerCase(Locale.ROOT)))
            return Verdict.deny("refusing a PostgreSQL system database", parsed.redacted());
        if (SUPERUSER_NAMES.contains(parsed.user().toLowerCase(Locale.ROOT)))
            return Verdict.deny("refusing a default PostgreSQL superuser", parsed.redacted());

        Set<String> allowedDatabases = csv(env.get(ALLOWED_DATABASES_ENV));
        if (allowedDatabases.isEmpty())
            return Verdict.deny(ALLOWED_DATABASES_ENV + " must name the dedicated test database(s)",
                parsed.redacted());
        if (!allowedDatabases.contains(parsed.database()))
            return Verdict.deny("database is not in the explicit allowlist", parsed.redacted());

        if (!isLoopback(parsed.host())) {
            boolean remoteAllowed = "1".equals(text(env.get(ALLOW_REMOTE_ENV)));
            Set<String> allowedHosts = csv(env.get(ALLOWED_HOSTS_ENV));
            boolean hostAllowed = allowedHosts.stream()
                .anyMatch(host -> host.equalsIgnoreCase(parsed.host()));
            if (!remoteAllowed || !hostAllowed)
                return Verdict.deny("remote test database requires explicit remote flag and host allowlist",
                    parsed.redacted());
        }
        return Verdict.allow(parsed.redacted());
    }

    /**
     * E2 half: verifies the connected role and database actually match the preflight target.
     *
     * <p>Run only after {@link #preflight(Map)} returned allowed. It creates nothing and writes nothing.
     */
    public static void verifyConnected(Connection connection, Target target) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(target, "target");
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("""
                 select current_database() as database,
                        current_user as username,
                        coalesce((select usesuper from pg_user where usename = current_user), false) as superuser
                 """)) {
            if (!row.next()) throw new GuardViolation("connected identity query returned no row");
            String database = row.getString("database");
            String username = row.getString("username");
            boolean superuser = row.getBoolean("superuser");
            if (!target.database().equals(database))
                throw new GuardViolation("connected database does not match the allowlisted target");
            if (!target.user().equals(username))
                throw new GuardViolation("connected user does not match the allowlisted target");
            if (superuser) throw new GuardViolation("connected role is a PostgreSQL superuser");
        }
        String expected = DEFAULT_PG_VERSION;
        String configured = System.getenv(PG_VERSION_ENV);
        if (configured != null && !configured.isBlank()) expected = configured.trim();
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("show server_version_num")) {
            if (!row.next()) throw new GuardViolation("server_version_num returned no row");
            String actual = row.getString(1);
            if (!expected.equals(actual))
                throw new GuardViolation("PostgreSQL version is " + actual + ", expected " + expected);
        }
    }

    public static Target parse(String url, String user) {
        if (url == null || !url.startsWith("jdbc:postgresql://"))
            throw new IllegalArgumentException("only jdbc:postgresql:// URLs are accepted");
        String rest = url.substring("jdbc:postgresql://".length());
        int slash = rest.indexOf('/');
        if (slash <= 0) throw new IllegalArgumentException("database name is missing from the JDBC URL");
        String authority = rest.substring(0, slash);
        if (authority.contains("@"))
            throw new IllegalArgumentException("userinfo in the JDBC URL is not accepted; use the env user");
        String path = rest.substring(slash + 1);
        int query = path.indexOf('?');
        String database = query >= 0 ? path.substring(0, query) : path;
        if (database.isBlank() || database.contains("/") || database.contains(";"))
            throw new IllegalArgumentException("the JDBC URL must name exactly one database");
        if (database.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("database name contains whitespace");

        String host;
        int port = 5432;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) throw new IllegalArgumentException("unterminated IPv6 host");
            host = authority.substring(1, close);
            if (close + 1 < authority.length()) {
                if (authority.charAt(close + 1) != ':')
                    throw new IllegalArgumentException("malformed JDBC authority");
                port = port(authority.substring(close + 2));
            }
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon >= 0) {
                host = authority.substring(0, colon);
                port = port(authority.substring(colon + 1));
            } else {
                host = authority;
            }
        }
        if (host.isBlank()) throw new IllegalArgumentException("host is missing from the JDBC URL");
        if (host.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("host contains whitespace");
        if (user == null || user.isBlank()) throw new IllegalArgumentException(USER_ENV + " is not set");
        return new Target(host, port, database, user);
    }

    private static int port(String value) {
        try {
            int port = Integer.parseInt(value);
            if (port < 1 || port > 65_535) throw new NumberFormatException("out of range");
            return port;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid PostgreSQL port in the JDBC URL");
        }
    }

    private static boolean isLoopback(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        return normalized.equals("localhost")
            || normalized.equals("127.0.0.1")
            || normalized.equals("::1")
            || normalized.equals("0:0:0:0:0:0:0:1");
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Set<String> csv(String value) {
        if (value == null || value.isBlank()) return Set.of();
        var values = new LinkedHashSet<String>();
        Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(entry -> !entry.isEmpty())
            .forEach(values::add);
        return Set.copyOf(values);
    }
}
