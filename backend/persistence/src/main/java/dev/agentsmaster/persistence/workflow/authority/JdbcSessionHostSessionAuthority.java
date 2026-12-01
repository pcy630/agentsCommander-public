package dev.agentsmaster.persistence.workflow.authority;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The real server-side A-03 verifier. It reads the Spring Session row and the serialized attribute
 * bytes directly on the caller's bound transaction connection; it never calls the session
 * repository, whose configured {@code REQUIRES_NEW} would suspend the transaction that holds the
 * administrator/session/attribute locks.
 *
 * <p>Production wiring points the configured {@code JdbcIndexedSessionRepository} at the same
 * conversion service this class uses, so the bytes decoded here are exactly the bytes the server
 * session repository writes. Missing required attributes are 401; undecodable bytes and every
 * lock/connection failure are 503 rollback-only. A transaction-scoped advisory marker is taken after
 * the row locks at the same PostgreSQL savepoint depth; consumption checks the marker in
 * {@code pg_locks} and re-reads the facts on the actual bound connection.
 */
public final class JdbcSessionHostSessionAuthority implements HostSessionAuthority {
    private static final AtomicLong NEXT_MARKER = new AtomicLong(ThreadLocalRandom.current().nextLong());

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final ConversionService conversion;

    public JdbcSessionHostSessionAuthority(JdbcTemplate jdbc) {
        this(jdbc, defaultSessionConversionService());
    }

    public JdbcSessionHostSessionAuthority(JdbcTemplate jdbc, ConversionService conversion) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.dataSource = Objects.requireNonNull(jdbc.getDataSource(), "dataSource");
        this.conversion = Objects.requireNonNull(conversion, "conversion");
    }

    /**
     * The exact default conversion service used by {@code JdbcIndexedSessionRepository} 4.1.1:
     * JDK serialization for attribute values. Production configuration also installs this instance on
     * the repository, so there is one serializer for writes and authority reads.
     */
    public static ConversionService defaultSessionConversionService() {
        GenericConversionService service = new GenericConversionService();
        service.addConverter(Object.class, byte[].class, new SerializingConverter());
        service.addConverter(byte[].class, Object.class, new DeserializingConverter());
        return service;
    }

    public ConversionService conversionService() {
        return conversion;
    }

    @Override
    public VerifiedHostAuthority verify(CurrentTransactionConnection currentTransactionConnection,
                                        AuthenticatedServerSessionRef ref) {
        Objects.requireNonNull(ref, "ref");
        if (ref.actorId() == null || ref.sessionId() == null || ref.sessionId().isBlank()) {
            throw new HostAuthorityFailure.AuthenticationFactFailure("MISSING_AUTHENTICATION_FACT");
        }
        if (ref.expiresAtEpochMillis() <= System.currentTimeMillis()) {
            throw new HostAuthorityFailure.AuthenticationFactFailure("AUTH_EXPIRED");
        }
        Objects.requireNonNull(currentTransactionConnection, "currentTransactionConnection");
        if (!currentTransactionConnection.active() || !currentTransactionConnection.boundTo(dataSource)) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("NOT_TRANSACTION_CONNECTION");
        }

        try {
            AdminRow admin = one(jdbc.query("""
                select actor_id,enabled,credential_generation
                from console_administrator where singleton for share
                """, (rs, n) -> new AdminRow(rs.getObject(1, UUID.class), rs.getBoolean(2),
                    rs.getLong(3))), "UNKNOWN_ACTOR");
            if (!admin.actorId().equals(ref.actorId())) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("UNKNOWN_ACTOR");
            }
            if (!admin.enabled()) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("ADMIN_DISABLED");
            }
            if (admin.generation() != ref.credentialGeneration()) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("GENERATION_MISMATCH");
            }

            SessionRow session = one(jdbc.query("""
                select primary_id,expiry_time from spring_session where session_id=? for share
                """, (rs, n) -> new SessionRow(rs.getString(1), rs.getLong(2)), ref.sessionId()),
                "SESSION_MISSING");
            if (session.expiryTime() <= System.currentTimeMillis()) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("SESSION_EXPIRED");
            }

            Map<String, byte[]> attributes = attributes(session.primaryId(), true);
            Object actorValue = decode(attributes, ServerSessionAttributes.ACTOR, "MISSING_ACTOR");
            Object generationValue = decode(attributes, ServerSessionAttributes.GENERATION,
                "MISSING_GENERATION");
            Object expiresValue = decode(attributes, ServerSessionAttributes.EXPIRES, "MISSING_EXPIRES");

            if (!(actorValue instanceof UUID actor)) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("ACTOR_INVALID");
            }
            if (!(generationValue instanceof Long generation) || generation < 0) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("GENERATION_INVALID");
            }
            if (!(expiresValue instanceof Long consoleExpiry)) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("EXPIRES_INVALID");
            }
            if (!actor.equals(ref.actorId()) || !actor.equals(admin.actorId())) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("ACTOR_MISMATCH");
            }
            if (generation != ref.credentialGeneration() || generation != admin.generation()) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("GENERATION_MISMATCH");
            }
            if (consoleExpiry != ref.expiresAtEpochMillis()) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("AUTH_EXPIRY_MISMATCH");
            }
            long now = System.currentTimeMillis();
            if (consoleExpiry <= now || session.expiryTime() <= now) {
                throw new HostAuthorityFailure.AuthenticationFactFailure("AUTH_EXPIRED");
            }

            long effectiveExpiry = Math.min(consoleExpiry, session.expiryTime());
            long marker = acquireMarker();
            return VerifiedHostAuthority.issue(dataSource, currentTransactionConnection, admin.actorId(),
                admin.generation(), ref.sessionId(), effectiveExpiry, marker,
                connection -> revalidate(connection, admin.actorId(), admin.generation(),
                    ref.sessionId(), session.primaryId(), consoleExpiry, session.expiryTime(), marker));
        } catch (HostAuthorityFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("SESSION_LOCK_UNAVAILABLE");
        }
    }

    /**
     * Consumption proof: marker still present on this backend, and plain same-connection reads see the
     * current transaction's own changes. External changes are blocked by the original SHARE locks while
     * the marker survives; if a savepoint rollback released those locks, the marker is gone first.
     */
    private void revalidate(Connection connection, UUID expectedActor, long expectedGeneration,
                            String expectedSessionId, String expectedPrimaryId, long expectedConsoleExpiry,
                            long expectedSessionExpiry, long marker) {
        try {
            if (!markerHeld(marker)) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_LOCK_RELEASED");
            }
            List<AdminRow> adminRows = jdbc.query("""
                select actor_id,enabled,credential_generation from console_administrator where singleton
                """, (rs, n) -> new AdminRow(rs.getObject(1, UUID.class), rs.getBoolean(2), rs.getLong(3)));
            if (adminRows.size() != 1) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_ADMIN_CHANGED");
            }
            AdminRow admin = adminRows.getFirst();
            if (!admin.enabled() || !admin.actorId().equals(expectedActor)
                || admin.generation() != expectedGeneration) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_ADMIN_CHANGED");
            }
            List<SessionRow> sessions = jdbc.query("""
                select primary_id,expiry_time from spring_session where session_id=?
                """, (rs, n) -> new SessionRow(rs.getString(1), rs.getLong(2)), expectedSessionId);
            if (sessions.size() != 1) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_SESSION_CHANGED");
            }
            SessionRow session = sessions.getFirst();
            long now = System.currentTimeMillis();
            if (!session.primaryId().equals(expectedPrimaryId)
                || session.expiryTime() != expectedSessionExpiry
                || session.expiryTime() <= now || expectedConsoleExpiry <= now) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_SESSION_EXPIRED");
            }
            Map<String, byte[]> attributes = attributes(expectedPrimaryId, false);
            Object actorValue = decodeForConsumption(attributes, ServerSessionAttributes.ACTOR, "AUTHORITY_ACTOR_MISSING");
            Object generationValue = decodeForConsumption(attributes, ServerSessionAttributes.GENERATION,
                "AUTHORITY_GENERATION_MISSING");
            Object expiresValue = decodeForConsumption(attributes, ServerSessionAttributes.EXPIRES,
                "AUTHORITY_EXPIRES_MISSING");
            if (!(actorValue instanceof UUID actor) || !actor.equals(expectedActor)
                || !(generationValue instanceof Long generation) || generation != expectedGeneration
                || !(expiresValue instanceof Long consoleExpiry) || consoleExpiry != expectedConsoleExpiry) {
                throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_FACTS_CHANGED");
            }
        } catch (HostAuthorityFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("AUTHORITY_REVALIDATION_FAILED");
        }
    }

    private Map<String, byte[]> attributes(String primaryId, boolean lock) {
        String sql = "select attribute_name,attribute_bytes from spring_session_attributes "
            + "where session_primary_id=?" + (lock ? " for share" : "");
        return jdbc.query(sql, rs -> {
            Map<String, byte[]> values = new java.util.HashMap<>();
            while (rs.next()) values.put(rs.getString(1), rs.getBytes(2));
            return values;
        }, primaryId);
    }

    private Object decode(Map<String, byte[]> attributes, String name, String missingCode) {
        byte[] bytes = attributes.get(name);
        if (bytes == null) {
            throw new HostAuthorityFailure.AuthenticationFactFailure(missingCode);
        }
        try {
            return conversion.convert(bytes, Object.class);
        } catch (RuntimeException failure) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("SESSION_ATTRIBUTE_UNDECODABLE");
        }
    }

    private Object decodeForConsumption(Map<String, byte[]> attributes, String name, String missingCode) {
        try {
            return decode(attributes, name, missingCode);
        } catch (HostAuthorityFailure.AuthenticationFactFailure missing) {
            // A fact that disappeared after issue is an authority-lifecycle failure, not a fresh login.
            throw new HostAuthorityFailure.TransactionIntegrityFailure(missingCode);
        }
    }

    private long acquireMarker() {
        long marker = NEXT_MARKER.getAndIncrement();
        jdbc.query("select pg_advisory_xact_lock_shared(?,?)",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null,
            (int) (marker >>> 32), (int) marker);
        return marker;
    }

    private boolean markerHeld(long marker) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from pg_catalog.pg_locks
              where locktype='advisory' and pid=pg_backend_pid() and granted and mode='ShareLock'
                and objsubid=2 and classid::bigint=? and objid::bigint=?)
            """, Boolean.class, Integer.toUnsignedLong((int) (marker >>> 32)),
            Integer.toUnsignedLong((int) marker)));
    }

    private static <T> T one(List<T> rows, String missingCode) {
        if (rows.size() != 1) {
            throw new HostAuthorityFailure.AuthenticationFactFailure(missingCode);
        }
        return rows.getFirst();
    }

    private record AdminRow(UUID actorId, boolean enabled, long generation) {
    }

    private record SessionRow(String primaryId, long expiryTime) {
    }
}
