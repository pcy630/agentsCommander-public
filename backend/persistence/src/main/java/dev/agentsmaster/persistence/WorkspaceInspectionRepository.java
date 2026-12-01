package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.InspectionOperation;
import dev.agentsmaster.adapter_api.InspectionRequest;
import dev.agentsmaster.adapter_api.InspectionView;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable one-at-a-time read-only inspection queue. It never creates a native task, never consumes
 * a native event receipt and always mutates its counters under the single {@code inspection_capacity}
 * row lock. A queued row is a job, never a container: the runner claims SQL only and performs the
 * bounded file I/O outside this transaction.
 */
public final class WorkspaceInspectionRepository {
    public record InspectionClaim(UUID inspectionId, UUID actorId, UUID sessionId, UUID workspaceCopyId,
                                  UUID claimToken, InspectionOperation operation,
                                  String relativePath, String directoryAfter) {}

    public static final int MAX_RUNNING = 1;
    public static final int MAX_QUEUED = 64;
    public static final int MAX_METADATA_GLOBAL = 256;
    public static final int MAX_METADATA_ACTOR = 64;
    public static final int MAX_RESULT_JSON = 2_097_152;
    public static final long MAX_RESULT_BYTES_GLOBAL = 33_554_432L;
    public static final long MAX_RESULT_BYTES_ACTOR = 16_777_216L;
    public static final Duration QUEUE_TTL = Duration.ofSeconds(60);
    public static final Duration RETENTION = Duration.ofHours(24);
    public static final Duration START_SLACK = Duration.ofSeconds(10);
    public static final Duration FILE_DEADLINE = Duration.ofSeconds(5);
    public static final Duration DIFF_DEADLINE = Duration.ofSeconds(10);

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> TERMINAL = Set.of("READY", "FAILED");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final WorkspaceAvailabilityRepository availability;

    public WorkspaceInspectionRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.availability = new WorkspaceAvailabilityRepository(jdbc, transactions);
    }

    /** Actor-authorized job creation. Replay of the same actor+key returns the original job. */
    public InspectionView create(UUID actorId, UUID copyId, String key, InspectionRequest input) {
        RequestLimits.id(actorId); RequestLimits.id(copyId); RequestLimits.key(key);
        if (input == null || input.sessionId() == null || input.operation() == null)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String relative = normalizeRelative(input.relativePath());
        String after = normalizeDirectory(input.directoryAfter());
        // LIST may enumerate the copy root; a diff may filter by one path or cover the whole copy.
        boolean rootAllowed = input.operation() == InspectionOperation.LIST
            || input.operation() == InspectionOperation.DIFF_WORKTREE
            || input.operation() == InspectionOperation.DIFF_INDEX;
        if (!rootAllowed && relative.isEmpty()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String canonical = CommandIdempotency.json(List.of("inspection-v1", input.sessionId().toString(),
            input.operation().name(), relative, after));
        String hash = CommandIdempotency.hash(canonical);
        return transactions.execute(status -> {
            // A missing idempotency row cannot be row-locked; serialize same-key creation explicitly.
            jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {},
                CommandIdempotency.json(List.of(actorId.toString(), "inspection-create", key)));
            jdbc.query("select session_id from sessions where session_id=? and actor_id=? for update", rs -> {}, input.sessionId(), actorId);
            lockCapacity();
            var existing = jdbc.query("select inspection_id,payload_hash from workspace_inspections where actor_id=? and idempotency_key=? for update",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}, actorId, key);
            if (!existing.isEmpty()) {
                if (!hash.equals(existing.getFirst()[1])) throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
                return load(actorId, (UUID) existing.getFirst()[0]);
            }
            var owned = jdbc.query("select session_id from sessions where session_id=? and actor_id=? and workspace_copy_id=?",
                (rs, n) -> rs.getObject(1, UUID.class), input.sessionId(), actorId, copyId);
            if (owned.size() != 1) throw new RepositoryException(ErrorCode.NOT_FOUND);
            var observation = availability.read(actorId, copyId);
            if (!"AVAILABLE".equals(observation.physicalStatus())) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            var capacity = capacity();
            long actorMetadata = count("select count(*) from workspace_inspections where actor_id=?", actorId);
            if (capacity[0] + 1 > MAX_METADATA_GLOBAL || actorMetadata + 1 > MAX_METADATA_ACTOR || capacity[1] + 1 > MAX_QUEUED)
                throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
            Instant now = Instant.now();
            UUID inspectionId = UUID.randomUUID();
            jdbc.update("""
                insert into workspace_inspections(inspection_id,actor_id,session_id,workspace_copy_id,operation,relative_path,directory_after,
                    idempotency_key,payload_hash,status,created_at,updated_at,expires_at,deadline_at)
                values (?,?,?,?,?,?,?,?,?,'QUEUED',?,?,?,?)""",
                inspectionId, actorId, input.sessionId(), copyId, input.operation().name(), relative, after, key, hash,
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now.plus(RETENTION)), Timestamp.from(now.plus(QUEUE_TTL)));
            jdbc.update("update inspection_capacity set metadata_count=metadata_count+1, queued_count=queued_count+1 where singleton=true");
            return new InspectionView(inspectionId, "QUEUED", input.operation(), List.of(), null, null, false, null, null, null, false, List.of());
        });
    }

    /** Short SQL-only claim: never opens the tool. Empty when another job already runs. */
    public Optional<InspectionClaim> claim() {
        return transactions.execute(status -> {
            lockCapacity();
            Instant now = Instant.now();
            int queuedTimeout = jdbc.update("update workspace_inspections set status='FAILED', error_code='JOB_QUEUE_TIMEOUT', updated_at=? where status='QUEUED' and deadline_at<=?", Timestamp.from(now), Timestamp.from(now));
            if (queuedTimeout > 0) jdbc.update("update inspection_capacity set queued_count=greatest(queued_count-?,0) where singleton=true", queuedTimeout);
            long running = jdbc.queryForObject("select running_count from inspection_capacity where singleton=true", Long.class);
            if (running >= MAX_RUNNING) return Optional.empty();
            var rows = jdbc.query("""
                select inspection_id,actor_id,session_id,workspace_copy_id,operation,relative_path,directory_after
                from workspace_inspections where status='QUEUED'
                order by created_at, inspection_id limit 1 for update skip locked""",
                (rs, n) -> new InspectionClaim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                    rs.getObject(4, UUID.class), null, InspectionOperation.valueOf(rs.getString(5)), rs.getString(6), rs.getString(7)));
            if (rows.isEmpty()) return Optional.empty();
            InspectionClaim queued = rows.getFirst();
            UUID claimToken = UUID.randomUUID();
            Instant deadline = now.plus(workDeadline(queued.operation())).plus(START_SLACK);
            if (jdbc.update("update workspace_inspections set status='RUNNING', claim_token=?, claimed_at=?, deadline_at=?, updated_at=? where inspection_id=? and status='QUEUED'",
                claimToken, Timestamp.from(now), Timestamp.from(deadline), Timestamp.from(now), queued.inspectionId()) != 1)
                return Optional.empty();
            jdbc.update("update inspection_capacity set queued_count=greatest(queued_count-1,0), running_count=running_count+1 where singleton=true");
            return Optional.of(new InspectionClaim(queued.inspectionId(), queued.actorId(), queued.sessionId(), queued.workspaceCopyId(),
                claimToken, queued.operation(), queued.relativePath(), queued.directoryAfter()));
        });
    }

    /** Exact-token completion. A repeated completion for an already READY job with the same token is idempotent. */
    public boolean complete(InspectionClaim claim, InspectionView result) {
        requireClaim(claim);
        if (result == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String json = JSON.writeValueAsString(result);
        long bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_RESULT_JSON) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            lockCapacity();
            var rows = jdbc.query("select status,claim_token from workspace_inspections where inspection_id=? for update",
                (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class)}, claim.inspectionId());
            if (rows.isEmpty()) return false;
            String state = (String) rows.getFirst()[0];
            UUID token = (UUID) rows.getFirst()[1];
            if (token == null || !claim.claimToken().equals(token)) return false;
            if ("READY".equals(state)) return true;
            if (!"RUNNING".equals(state)) return false;
            Instant now = Instant.now();
            var capacity = capacity();
            long actorBytes = count("select coalesce(sum(result_bytes),0) from workspace_inspections where actor_id=?", claim.actorId());
            if (capacity[3] + bytes > MAX_RESULT_BYTES_GLOBAL || actorBytes + bytes > MAX_RESULT_BYTES_ACTOR) {
                jdbc.update("update workspace_inspections set status='FAILED', error_code='RESULT_CAPACITY', claim_token=null, updated_at=? where inspection_id=? and status='RUNNING' and claim_token=?",
                    Timestamp.from(now), claim.inspectionId(), token);
                jdbc.update("update inspection_capacity set running_count=greatest(running_count-1,0) where singleton=true");
                return false;
            }
            // The claim token is retained on READY so a repeated completion with the same token stays idempotent.
            if (jdbc.update("""
                update workspace_inspections set status='READY', result_json=cast(? as jsonb), result_bytes=?, artifact_id=?,
                    error_code=null, updated_at=?, expires_at=?
                where inspection_id=? and status='RUNNING' and claim_token=?""",
                json, bytes, result.artifactId(), Timestamp.from(now), Timestamp.from(now.plus(RETENTION)), claim.inspectionId(), token) != 1)
                return false;
            jdbc.update("update inspection_capacity set running_count=greatest(running_count-1,0), result_bytes=result_bytes+? where singleton=true", bytes);
            return true;
        }));
    }

    /** Exact running-token CAS to a fixed failure. Never downgrades a READY job. */
    public boolean fail(InspectionClaim claim, String errorCode) {
        requireClaim(claim);
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            // Capacity first: every path takes the capacity lock before any job row to avoid deadlocks.
            lockCapacity();
            var rows = jdbc.query("select status,claim_token,error_code from workspace_inspections where inspection_id=? for update",
                (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3)}, claim.inspectionId());
            if (rows.isEmpty()) return false;
            String state = (String) rows.getFirst()[0];
            if (!"RUNNING".equals(state)) return "FAILED".equals(state) && errorCode.equals(rows.getFirst()[2]);
            if (!claim.claimToken().equals(rows.getFirst()[1])) return false;
            if (jdbc.update("update workspace_inspections set status='FAILED', error_code=?, claim_token=null, updated_at=? where inspection_id=? and status='RUNNING' and claim_token=?",
                errorCode, Timestamp.from(Instant.now()), claim.inspectionId(), claim.claimToken()) != 1) return false;
            jdbc.update("update inspection_capacity set running_count=greatest(running_count-1,0) where singleton=true");
            return true;
        }));
    }

    /** Actor-scoped read. 404 when absent, 410 past retention, never an absolute host path. */
    public InspectionView read(UUID actorId, UUID inspectionId) {
        RequestLimits.id(actorId); RequestLimits.id(inspectionId);
        return load(actorId, inspectionId);
    }

    /** Actor-authorized terminal release. Missing/repeat release succeeds; live jobs conflict. */
    public void release(UUID actorId, UUID inspectionId) {
        RequestLimits.id(actorId); RequestLimits.id(inspectionId);
        transactions.executeWithoutResult(status -> {
            lockCapacity();
            var rows = jdbc.query("select actor_id,status,result_bytes from workspace_inspections where inspection_id=? for update",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)}, inspectionId);
            if (rows.isEmpty()) return;
            if (!actorId.equals(rows.getFirst()[0])) throw new RepositoryException(ErrorCode.NOT_FOUND);
            String state = (String) rows.getFirst()[1];
            if (!TERMINAL.contains(state)) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            long bytes = (Long) rows.getFirst()[2];
            jdbc.update("delete from workspace_inspections where inspection_id=?", inspectionId);
            jdbc.update("update inspection_capacity set metadata_count=greatest(metadata_count-1,0), result_bytes=greatest(result_bytes-?,0) where singleton=true", bytes);
        });
    }

    /** Batched GC of terminal jobs past 24 h retention under the capacity lock. Never touches RUNNING. */
    public int expire(Instant now, int limit) {
        int bounded = Math.max(1, Math.min(limit, 100));
        return transactions.execute(status -> {
            lockCapacity();
            var due = jdbc.query("select inspection_id,result_bytes from workspace_inspections where status in ('READY','FAILED') and expires_at<=? order by expires_at, inspection_id limit ?",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getLong(2)}, Timestamp.from(now), bounded);
            long metadata = 0, bytes = 0;
            for (var row : due) {
                if (jdbc.update("delete from workspace_inspections where inspection_id=? and status in ('READY','FAILED')", row[0]) == 1) {
                    metadata++;
                    bytes += (Long) row[1];
                }
            }
            if (metadata > 0) jdbc.update("update inspection_capacity set metadata_count=greatest(metadata_count-?,0), result_bytes=greatest(result_bytes-?,0) where singleton=true", metadata, bytes);
            return (int) metadata;
        });
    }

    /** Manager restart proof only: old RUNNING jobs fail and the running counter returns to zero. */
    public void failInterruptedClaims() {
        transactions.executeWithoutResult(status -> {
            lockCapacity();
            jdbc.update("update workspace_inspections set status='FAILED', error_code='RUNNER_RESTARTED', claim_token=null, updated_at=? where status='RUNNING'", Timestamp.from(Instant.now()));
            jdbc.update("update inspection_capacity set running_count=0 where singleton=true");
        });
    }

    // --- internal -------------------------------------------------------------------------------

    private InspectionView load(UUID actorId, UUID inspectionId) {
        var rows = jdbc.query("select status,operation,result_json,error_code,artifact_id,expires_at from workspace_inspections where inspection_id=? and actor_id=?",
            (rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()}, inspectionId, actorId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        String state = (String) rows.getFirst()[0];
        InspectionOperation operation = InspectionOperation.valueOf((String) rows.getFirst()[1]);
        Instant expiresAt = (Instant) rows.getFirst()[5];
        if (expiresAt == null || !Instant.now().isBefore(expiresAt)) throw new RepositoryException(ErrorCode.INSPECTION_EXPIRED);
        if ("READY".equals(state)) return readReadyView((String) rows.getFirst()[2]);
        if ("FAILED".equals(state)) return new InspectionView(inspectionId, "FAILED", operation, List.of(), null, null, false, (String) rows.getFirst()[3], null, null, false, List.of());
        return new InspectionView(inspectionId, state, operation, List.of(), null, null, false, null, null, null, false, List.of());
    }

    /**
     * Reads one READY result. Older results were stored with ten fields; Jackson rejects a missing
     * primitive, so only a truly absent {@code binary}/{@code warnings} is defaulted before binding.
     * A present-but-wrong type and an explicit {@code binary:null} stay strict failures, and a null
     * warnings array is normalized to an empty list by the view constructor.
     */
    private static InspectionView readReadyView(String json) {
        var node = JSON.readTree(json);
        if (node.isObject()) {
            if (!node.has("binary")) ((tools.jackson.databind.node.ObjectNode) node).put("binary", false);
            if (!node.has("warnings")) ((tools.jackson.databind.node.ObjectNode) node).putArray("warnings");
        }
        return JSON.treeToValue(node, InspectionView.class);
    }

    private static void requireClaim(InspectionClaim claim) {
        if (claim == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.id(claim.inspectionId()); RequestLimits.id(claim.actorId());
        RequestLimits.id(claim.sessionId()); RequestLimits.id(claim.workspaceCopyId()); RequestLimits.id(claim.claimToken());
        if (claim.operation() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    private void lockCapacity() { jdbc.query("select singleton from inspection_capacity where singleton=true for update", rs -> {}); }

    /** {metadata_count, queued_count, running_count, result_bytes}. */
    private long[] capacity() {
        var rows = jdbc.query("select metadata_count,queued_count,running_count,result_bytes from inspection_capacity where singleton=true",
            (rs, n) -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)});
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        return rows.getFirst();
    }

    private long count(String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        return value == null ? 0L : value;
    }

    private static Duration workDeadline(InspectionOperation operation) {
        return operation == InspectionOperation.DIFF_WORKTREE || operation == InspectionOperation.DIFF_INDEX ? DIFF_DEADLINE : FILE_DEADLINE;
    }

    static String normalizeRelative(String value) {
        if (value == null || value.isEmpty()) return "";
        if (value.getBytes(StandardCharsets.UTF_8).length > 1024 || value.indexOf('\0') >= 0
            || value.indexOf('\\') >= 0 || value.startsWith("/")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var parts = new ArrayDeque<String>();
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            parts.addLast(part);
        }
        if (parts.size() > 32) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return String.join("/", parts);
    }

    static String normalizeDirectory(String value) {
        if (value == null || value.isEmpty()) return "";
        if (value.getBytes(StandardCharsets.UTF_8).length > 1024 || value.indexOf('\0') >= 0
            || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.equals(".") || value.equals(".."))
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return value;
    }
}
