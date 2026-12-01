package dev.agentsmaster.persistence;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Physical workspace availability. It stores only the curated copy/agent/state tuple, the observed
 * status and time, and optionally a runner-native diagnostic code. No host path, credential or
 * native state is ever persisted here.
 */
public final class WorkspaceAvailabilityRepository {
    /** An observation is trustworthy for 30 seconds after it was published. */
    public static final Duration VALIDITY = Duration.ofSeconds(30);

    /** Persistence-level projection of a runtime observation; keeps this module free of runtime types. */
    public record Observation(UUID actorId, UUID agentId, UUID copyId, UUID stateId, String status, Instant observedAt, String errorCode) {}

    public record Availability(String physicalStatus, Instant observedAt, String errorCode) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public WorkspaceAvailabilityRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public WorkspaceAvailabilityRepository(JdbcTemplate jdbc) { this(jdbc, null); }

    /** Upsert the exact tuple. The stored status is the curated projection, never the native one. */
    public void publish(Observation observation) {
        Objects.requireNonNull(observation, "observation");
        if (!Set.of("READY", "UNAVAILABLE", "STALE").contains(observation.status()))
            throw new RepositoryException(dev.agentsmaster.adapter_api.ErrorCode.INVALID_REQUEST);
        String status = switch (observation.status()) {
            case "READY" -> "AVAILABLE";
            case "UNAVAILABLE" -> "UNAVAILABLE";
            default -> "UNVERIFIED";
        };
        String errorCode = observation.errorCode() == null || observation.errorCode().isBlank() ? null : observation.errorCode();
        Runnable upsert = () -> jdbc.update("""
            insert into workspace_availability(actor_id,agent_id,copy_id,state_id,physical_status,observed_at,error_code)
            values (?,?,?,?,?,?,?)
            on conflict (actor_id,agent_id,copy_id,state_id) do update
                set physical_status=excluded.physical_status, observed_at=excluded.observed_at, error_code=excluded.error_code""",
            observation.actorId(), observation.agentId(), observation.copyId(), observation.stateId(),
            status, Timestamp.from(observation.observedAt()), errorCode);
        if (transactions == null) upsert.run();
        else transactions.executeWithoutResult(state -> upsert.run());
    }

    /** Most recent observation for one copy; derived status for display. */
    public Availability read(UUID actorId, UUID copyId) {
        RequestLimits.id(actorId); RequestLimits.id(copyId);
        var rows = jdbc.query("select physical_status,observed_at,error_code from workspace_availability where actor_id=? and copy_id=? order by observed_at desc limit 1",
            (rs, n) -> new Object[]{rs.getString(1), rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant(), rs.getString(3)}, actorId, copyId);
        if (rows.isEmpty()) return new Availability("UNVERIFIED", null, null);
        return derive((String) rows.getFirst()[0], (Instant) rows.getFirst()[1], (String) rows.getFirst()[2], Instant.now());
    }

    /** AVAILABLE/UNAVAILABLE while fresh, STALE once the 30 s window lapses, UNVERIFIED when unobserved. */
    public static Availability derive(String physicalStatus, Instant observedAt, String errorCode, Instant now) {
        if (physicalStatus == null) return new Availability("UNVERIFIED", null, null);
        if (observedAt == null || !observedAt.plus(VALIDITY).isAfter(now)) return new Availability("STALE", observedAt, errorCode);
        return new Availability(physicalStatus, observedAt, errorCode);
    }
}
