package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable, resumable project-operation queue (V13, extended by V18). Web only accepts a request and
 * returns an operationId; the Runner performs the fixed helper verbs. Every row pins the exact logical
 * root/relative path and, for agent verbs, the exact {@code (agent, state namespace, template)} tuple
 * it was accepted for, so a retry reuses the same resource identity instead of rebuilding a random set
 * of directories. The PROVISION/BIND_AGENT/CREATE_FOLDER_PROJECT rows double as the single admission
 * fence: the partial unique index admits at most one such row in WAITING_FOR_IDLE/RUNNING/VERIFYING.
 * Nothing here ever fabricates a READY/available state — an unprepared copy has no session and no
 * terminal success.
 */
public final class ProjectOperationRepository {
    /** One idempotency operation name shared by all five verbs: the key space is per (actor, key). */
    private static final String OPERATION = "project_operation";
    private static final int MAX_RESULT_BYTES = 4096;
    private static final int MAX_RECEIPT_BYTES = 2048;
    private static final int MAX_RELATIVE_PATH = 1024;
    /** The most a browse cursor can be: the helper emits the last entry name, a POSIX filename (≤255). */
    private static final int MAX_CURSOR = 255;
    /** One new folder name is a single path segment, bounded like the mkdir endpoint's own limit. */
    private static final int MAX_FOLDER_NAME = 80;

    /** An actor-scoped projection of one operation; listing/created-path come from the stored result. */
    public record Operation(UUID operationId, String kind, String rootId, String relativePath, String projectName,
                            String newFolderName, UUID agentId, UUID workspaceCopyId, UUID sessionId, String status,
                            String stage, String errorCode, String message, String foldersJson, String folderJson,
                            Instant updatedAt) {}
    /** The exact identity a queued operation was accepted for, as the Runner needs to run it. */
    public record Queued(UUID operationId, UUID actorId, String kind, String rootId, String relativePath, String projectName,
                         UUID agentId, UUID stateNamespaceId, String templateId,
                         UUID workspaceId, UUID workspaceCopyId, String packetJson, String receiptsJson) {}
    public record Accepted(UUID operationId, String status) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public ProjectOperationRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** Accepts a read-only one-level listing; idempotent on (actor, Idempotency-Key). */
    public Accepted acceptBrowse(UUID actorId, String key, String rootId, String relativePath, String cursor) {
        String root = root(rootId), relative = relative(relativePath);
        String cursorText = blankToNull(cursor);
        // A cursor is the last emitted entry name, which the helper caps at MAX_CURSOR (255, a POSIX
        // filename). Accepting the full 255 keeps the 201st entry reachable; a longer value is no real
        // cursor and is refused before it reaches the helper.
        if (cursorText != null && cursorText.length() > MAX_CURSOR) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String canonical = CommandIdempotency.json(List.of("project-operation-v1", "BROWSE", root, relative, cursorText == null ? "" : cursorText));
        Map<String, Object> packet = cursorText == null ? Map.of() : Map.of("cursor", cursorText);
        return accept(actorId, key, canonical,
            operationId -> insertOperation(operationId, actorId, "BROWSE", root, relative, null, null, null, null, null, null, packet, key, CommandIdempotency.hash(canonical)));
    }

    /** Accepts one directory segment under a logical source root; idempotent on (actor, Idempotency-Key). */
    public Accepted acceptMkdir(UUID actorId, String key, String rootId, String relativePath, String name) {
        String root = root(rootId), relative = relative(relativePath);
        folderName(name);
        String canonical = CommandIdempotency.json(List.of("project-operation-v1", "MKDIR", root, relative, name));
        Map<String, Object> packet = Map.of("name", name);
        return accept(actorId, key, canonical,
            operationId -> insertOperation(operationId, actorId, "MKDIR", root, relative, null, null, null, null, null, null, packet, key, CommandIdempotency.hash(canonical)));
    }

    /**
     * Accepts a copy of one source directory for one registered agent. The workspace and copy
     * identities are pre-generated here so a retry reuses the exact same resource identity. The
     * source root itself is never a project source: a caller that wants a project at the root must
     * name a new folder and submit the composite CREATE_FOLDER_PROJECT instead.
     */
    public Accepted acceptProvision(UUID actorId, String key, UUID agentId, String rootId, String relativePath, String name) {
        RequestLimits.id(agentId);
        String root = root(rootId), relative = relative(relativePath);
        RequestLimits.text(name, 200);
        if (relative.isEmpty()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var agent = owner(actorId, agentId);
        UUID workspaceId = UUID.randomUUID(), workspaceCopyId = UUID.randomUUID();
        String canonical = CommandIdempotency.json(List.of("project-operation-v1", "PROVISION", agentId.toString(), root, relative, name));
        return accept(actorId, key, canonical,
            operationId -> insertOperation(operationId, actorId, "PROVISION", root, relative, name, agentId, agent.stateNamespaceId(), agent.templateId(), workspaceId, workspaceCopyId, Map.of(), key, CommandIdempotency.hash(canonical)));
    }

    /**
     * Accepts one composite preparation: create one new folder segment under the pinned parent, then
     * provision that new directory and create its single session. The root is a legal parent here
     * because the new folder itself becomes the source; a retry reuses this exact identity and the
     * recorded mkdir receipt, never a second directory or copy.
     */
    public Accepted acceptCreateFolderProject(UUID actorId, String key, UUID agentId, String rootId,
                                              String parentRelativePath, String newFolderName, String name) {
        RequestLimits.id(agentId);
        String root = root(rootId), parent = relative(parentRelativePath);
        folderName(newFolderName);
        RequestLimits.text(name, 200);
        var agent = owner(actorId, agentId);
        UUID workspaceId = UUID.randomUUID(), workspaceCopyId = UUID.randomUUID();
        String canonical = CommandIdempotency.json(List.of("project-operation-v1", "CREATE_FOLDER_PROJECT",
            agentId.toString(), root, parent, newFolderName, name));
        Map<String, Object> packet = Map.of("newFolderName", newFolderName);
        return accept(actorId, key, canonical,
            operationId -> insertOperation(operationId, actorId, "CREATE_FOLDER_PROJECT", root, parent, name, agentId,
                agent.stateNamespaceId(), agent.templateId(), workspaceId, workspaceCopyId, packet, key, CommandIdempotency.hash(canonical)));
    }

    /**
     * Accepts completion of the missing (copy, agent, state) tuple of an existing copy. The copy must
     * belong to the actor; nothing is copied — V13 carries no foreign key on this column, so ownership
     * is validated here in application code.
     */
    public Accepted acceptBinding(UUID actorId, String key, UUID agentId, UUID copyId) {
        RequestLimits.id(agentId); RequestLimits.id(copyId);
        var agent = owner(actorId, agentId);
        Long owned = jdbc.queryForObject("select count(*) from workspace_copies where workspace_copy_id=? and actor_id=?", Long.class, copyId, actorId);
        if (owned == null || owned != 1L) throw new RepositoryException(ErrorCode.NOT_FOUND);
        String canonical = CommandIdempotency.json(List.of("project-operation-v1", "BIND_AGENT", agentId.toString(), copyId.toString()));
        return accept(actorId, key, canonical,
            operationId -> insertOperation(operationId, actorId, "BIND_AGENT", null, null, null, agentId, agent.stateNamespaceId(), agent.templateId(), null, copyId, Map.of(), key, CommandIdempotency.hash(canonical)));
    }

    /** Actor-scoped read; a foreign or unknown operation is absent, never another actor's row. */
    public Optional<Operation> find(UUID actorId, UUID operationId) {
        RequestLimits.id(actorId); RequestLimits.id(operationId);
        var rows = jdbc.query("""
            select operation_id,kind,root_id,relative_path,project_name,packet->>'newFolderName' as new_folder_name,
                   agent_id,workspace_copy_id,session_id,status,stage,
                   error_code,message, result->>'folders' as folders, result->>'folder' as folder, updated_at
            from project_operations where operation_id=? and actor_id=?""",
            (rs, n) -> new Operation(rs.getObject("operation_id", UUID.class), rs.getString("kind"), rs.getString("root_id"),
                rs.getString("relative_path"), rs.getString("project_name"), rs.getString("new_folder_name"),
                rs.getObject("agent_id", UUID.class),
                rs.getObject("workspace_copy_id", UUID.class), rs.getObject("session_id", UUID.class), rs.getString("status"),
                rs.getString("stage"), rs.getString("error_code"), rs.getString("message"), rs.getString("folders"),
                rs.getString("folder"), instant(rs.getTimestamp("updated_at"))), operationId, actorId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** The oldest REQUESTED operation regardless of kind, or empty when the queue is drained. */
    public Optional<Queued> nextQueued() {
        var rows = jdbc.query("""
            select operation_id,actor_id,kind,root_id,relative_path,project_name,agent_id,state_namespace_id,template_id,
                   workspace_id,workspace_copy_id,packet::text as packet,receipts::text as receipts
            from project_operations where status='REQUESTED'
            order by created_at, operation_id limit 1""", QUEUED);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * Establishes the admission fence by parking an agent verb as WAITING_FOR_IDLE. Returns false when
     * the partial unique index rejects the update because another operation already holds the fence.
     */
    public boolean beginWaiting(UUID operationId) {
        RequestLimits.id(operationId);
        try {
            return Boolean.TRUE.equals(transactions.execute(status -> {
                jdbc.execute("select pg_advisory_xact_lock(74192251)");
                if (probeBlocksFence(operationId)) return false;
                return jdbc.update("update project_operations set status='WAITING_FOR_IDLE', updated_at=? where operation_id=? and status='REQUESTED'",
                    Timestamp.from(Instant.now()), operationId) == 1;
            }));
        } catch (DataIntegrityViolationException conflict) {
            return false;
        }
    }

    /**
     * Claims one waiting (or still-queued) operation as RUNNING; empty when it is not claimable.
     * Business ownership raises CannotAcquireLockException so a parked agent verb remains retryable.
     */
    public Optional<Queued> startRunning(UUID operationId, UUID claimToken, Duration ttl) {
        RequestLimits.id(operationId); RequestLimits.id(claimToken);
        if (ttl == null || ttl.isNegative() || ttl.isZero()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        Instant now = Instant.now();
        try {
            return transactions.execute(status -> {
                jdbc.execute("select pg_advisory_xact_lock(74192251)");
                // Read-only verbs can start directly from REQUESTED; agent verbs cannot use that path
                // to establish a fence over a probe that won the shared admission lock first.
                if (probeBlocksFence(operationId)) return Optional.empty();
                if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from project_operations where operation_id=? and kind in ('PROVISION','BIND_AGENT','CREATE_FOLDER_PROJECT'))
                       and exists(select 1 from runtime_bindings where status<>'STOPPED')""", Boolean.class, operationId)))
                    throw new org.springframework.dao.CannotAcquireLockException("Business runtime still owns project preparation admission");
                int updated = jdbc.update("""
                    update project_operations set status='RUNNING', claim_token=?, claimed_at=?, deadline_at=?, updated_at=?
                    where operation_id=? and status in ('REQUESTED','WAITING_FOR_IDLE')""",
                    claimToken, Timestamp.from(now), Timestamp.from(now.plus(ttl)), Timestamp.from(now), operationId);
                return updated == 1 ? queued(operationId) : Optional.empty();
            });
        } catch (DataIntegrityViolationException conflict) {
            return Optional.empty();
        }
    }

    private boolean probeBlocksFence(UUID operationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from project_operations where operation_id=? and kind in ('PROVISION','BIND_AGENT','CREATE_FOLDER_PROJECT'))
               and exists(select 1 from agent_probe_runtime_leases where status<>'STOPPED')""", Boolean.class, operationId));
    }

    /** Extends the running lease for the current claim token; a foreign token never extends it. */
    public boolean keepAlive(UUID operationId, UUID claimToken, Duration ttl) {
        RequestLimits.id(operationId); RequestLimits.id(claimToken);
        if (ttl == null || ttl.isNegative() || ttl.isZero()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        Instant now = Instant.now();
        return jdbc.update("update project_operations set deadline_at=?, updated_at=? where operation_id=? and status='RUNNING' and claim_token=?",
            Timestamp.from(now.plus(ttl)), Timestamp.from(now), operationId, claimToken) == 1;
    }

    /**
     * Moves a RUNNING operation to VERIFYING. V13 pins {@code claim_token} to be non-null iff RUNNING,
     * so the token is consumed here and the verifier is guarded only by the VERIFYING state.
     */
    public boolean markVerifying(UUID operationId, UUID claimToken, String stage) {
        RequestLimits.id(operationId); RequestLimits.id(claimToken);
        RequestLimits.text(stage, 32);
        return jdbc.update("update project_operations set status='VERIFYING', stage=?, claim_token=null, updated_at=? where operation_id=? and status='RUNNING' and claim_token=?",
            stage, Timestamp.from(Instant.now()), operationId, claimToken) == 1;
    }

    /**
     * Completes an agent verb in one transaction: materialise the workspace/copy rows (PROVISION only,
     * idempotently) and exactly one session, then mark SUCCEEDED. A second call returns the original
     * session id and never creates a second row. The claim token guards a RUNNING row; a VERIFYING row
     * has already consumed its token.
     */
    public UUID succeed(UUID operationId, UUID claimToken) {
        RequestLimits.id(operationId);
        return transactions.execute(state -> {
            var rows = jdbc.query("""
                select actor_id,kind,agent_id,state_namespace_id,workspace_id,workspace_copy_id,project_name,session_id,status,claim_token,
                       receipts->'mkdir' as mkdir
                from project_operations where operation_id=? for update""", (rs, n) -> new Object[]{
                    rs.getObject("actor_id", UUID.class), rs.getString("kind"), rs.getObject("agent_id", UUID.class),
                    rs.getObject("state_namespace_id", UUID.class), rs.getObject("workspace_id", UUID.class),
                    rs.getObject("workspace_copy_id", UUID.class), rs.getString("project_name"), rs.getObject("session_id", UUID.class),
                    rs.getString("status"), rs.getObject("claim_token", UUID.class), rs.getString("mkdir")}, operationId);
            if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            var row = rows.getFirst();
            String current = (String) row[8];
            if ("SUCCEEDED".equals(current)) return (UUID) row[7];
            UUID claim = (UUID) row[9];
            boolean claimable = ("RUNNING".equals(current) && claimToken != null && claimToken.equals(claim))
                || "VERIFYING".equals(current);
            if (!claimable) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            UUID actorId = (UUID) row[0], agentId = (UUID) row[2], stateNamespaceId = (UUID) row[3];
            UUID workspaceId = (UUID) row[4], workspaceCopyId = (UUID) row[5];
            String projectName = (String) row[6], kind = (String) row[1];
            boolean composite = "CREATE_FOLDER_PROJECT".equals(kind);
            // The composite may only complete on the receipt of the directory it actually created; a
            // missing receipt means the session would point at a directory this operation never made.
            if (composite && row[10] == null) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            Instant now = Instant.now();
            UUID sessionId = (UUID) row[7];
            if (sessionId == null) {
                if ("PROVISION".equals(kind) || composite) {
                    jdbc.update("insert into workspaces(workspace_id,actor_id,name) values (?,?,?) on conflict do nothing", workspaceId, actorId, projectName);
                    jdbc.update("insert into workspace_copies(workspace_copy_id,workspace_id,actor_id,registered_path) values (?,?,?,?) on conflict do nothing",
                        workspaceCopyId, workspaceId, actorId, "provisioned/" + workspaceCopyId);
                }
                sessionId = UUID.randomUUID();
                jdbc.update("insert into sessions(session_id,actor_id,agent_id,workspace_copy_id,state_namespace_id,model) values (?,?,?,?,?,null)",
                    sessionId, actorId, agentId, workspaceCopyId, stateNamespaceId);
            }
            jdbc.update("""
                update project_operations set session_id=?, status='SUCCEEDED', stage=null, error_code=null, message=null,
                    result=case when kind='CREATE_FOLDER_PROJECT' then jsonb_build_object('folder', receipts->'mkdir') else result end,
                    claim_token=null, claimed_at=null, deadline_at=null, updated_at=? where operation_id=?""",
                sessionId, Timestamp.from(now), operationId);
            return sessionId;
        });
    }

    /** Records a terminal failure with its machine-readable code; a FAILED operation is never revived here. */
    public void fail(UUID operationId, UUID claimToken, String errorCode, String message) {
        RequestLimits.id(operationId);
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String reason = blankToNull(message);
        if (reason != null && reason.length() > 512) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        jdbc.update("""
            update project_operations set status='FAILED', error_code=?, message=?, stage=null, claim_token=null, claimed_at=null,
                deadline_at=null, updated_at=? where operation_id=? and ((status='RUNNING' and claim_token=?) or status='VERIFYING')""",
            errorCode, reason, Timestamp.from(Instant.now()), operationId, claimToken);
    }

    /**
     * Releases a non-terminal operation as FAILED with a specific reason, whatever stage it reached.
     * A parked agent verb holds the single global fence, so a claim that can no longer be taken must
     * still terminate the row: otherwise the fence would block every new business task until a restart.
     * Terminal rows are left untouched, so this is always safe to call.
     */
    public void abandon(UUID operationId, String errorCode, String message) {
        RequestLimits.id(operationId);
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String reason = blankToNull(message);
        if (reason != null && reason.length() > 512) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        jdbc.update("""
            update project_operations set status='FAILED', error_code=?, message=?, stage=null, claim_token=null,
                claimed_at=null, deadline_at=null, updated_at=?
            where operation_id=? and status in ('REQUESTED','WAITING_FOR_IDLE','RUNNING','VERIFYING')""",
            errorCode, reason, Timestamp.from(Instant.now()), operationId);
    }

    /** Returns a FAILED operation to the queue with the same identity; any other state is left as-is. */
    public Operation retry(UUID actorId, UUID operationId) {
        RequestLimits.id(actorId); RequestLimits.id(operationId);
        return transactions.execute(state -> {
            var rows = jdbc.query("select status from project_operations where operation_id=? and actor_id=? for update",
                (rs, n) -> rs.getString(1), operationId, actorId);
            if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            if ("FAILED".equals(rows.getFirst()))
                jdbc.update("""
                    update project_operations set status='REQUESTED', stage=null, error_code=null, message=null,
                        claim_token=null, claimed_at=null, deadline_at=null, updated_at=? where operation_id=?""",
                    Timestamp.from(Instant.now()), operationId);
            return find(actorId, operationId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        });
    }

    /**
     * Returns stale work to the queue after a restart: WAITING_FOR_IDLE/RUNNING/VERIFYING become
     * REQUESTED with claim fields cleared, so the fence never outlives its runner. REQUESTED/SUCCEEDED/
     * FAILED are terminal-or-queued and stay untouched. Returns the number of requeued rows.
     */
    public int reconcileAfterStartup() {
        return jdbc.update("""
            update project_operations set status='REQUESTED', stage=null, claim_token=null, claimed_at=null,
                deadline_at=null, updated_at=? where status in ('WAITING_FOR_IDLE','RUNNING','VERIFYING')""",
            Timestamp.from(Instant.now()));
    }

    /** True while any agent verb holds (or is waiting for) the single global preparation slot. */
    public boolean hasActiveFence() {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from project_operations where fenced)", Boolean.class));
    }

    /**
     * Persists one completed step receipt (a created folder or a finished provision) while the claim is
     * still held. The receipt is the only proof a later retry may resume from: without it, a repeated
     * mkdir is a real second attempt, never an adoption of a directory this operation did not create.
     */
    public boolean recordReceipt(UUID operationId, UUID claimToken, String step, String receiptJson) {
        RequestLimits.id(operationId); RequestLimits.id(claimToken);
        if (step == null || !step.matches("[a-z]{3,16}")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (receiptJson == null || receiptJson.isBlank()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String normalized;
        try {
            normalized = JSON.writeValueAsString(JSON.readValue(receiptJson, Map.class));
        } catch (RuntimeException invalid) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_RECEIPT_BYTES) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
        return jdbc.update("""
            update project_operations set receipts=receipts||jsonb_build_object(cast(? as text),cast(? as jsonb)), updated_at=?
            where operation_id=? and status='RUNNING' and claim_token=?""",
            step, normalized, Timestamp.from(Instant.now()), operationId, claimToken) == 1;
    }

    /** Stores the kind-specific result of a completed read-only verb and marks it SUCCEEDED. */
    public void recordResult(UUID operationId, UUID claimToken, String resultJson) {
        RequestLimits.id(operationId); RequestLimits.id(claimToken);
        if (resultJson == null || resultJson.isBlank()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String normalized;
        try {
            normalized = JSON.writeValueAsString(JSON.readValue(resultJson, Map.class));
        } catch (RuntimeException invalid) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_RESULT_BYTES) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
        jdbc.update("""
            update project_operations set status='SUCCEEDED', result=cast(? as jsonb), claim_token=null, claimed_at=null,
                deadline_at=null, updated_at=? where operation_id=? and status='RUNNING' and claim_token=?""",
            normalized, Timestamp.from(Instant.now()), operationId, claimToken);
    }

    // --- internal -----------------------------------------------------------------------------------

    private record AgentOwner(UUID stateNamespaceId, String templateId) {}

    /** Shared accept path: serialize on (actor, Idempotency-Key), replay the original, or insert once. */
    private Accepted accept(UUID actorId, String key, String canonical, Consumer<UUID> writer) {
        RequestLimits.id(actorId); RequestLimits.key(key);
        String hash = CommandIdempotency.hash(canonical);
        return transactions.execute(state -> {
            var existing = CommandIdempotency.lockAndFind(jdbc, actorId, OPERATION, key, hash);
            if (existing != null) return new Accepted(existing.commandId(), readStatus(actorId, existing.commandId()));
            UUID operationId = UUID.randomUUID();
            CommandIdempotency.insert(jdbc, operationId, actorId, OPERATION, key, canonical, null, null);
            // The idempotency ledger entry is already applied; it must not be dispatched as a runner command.
            jdbc.update("update commands set status='completed' where command_id=?", operationId);
            writer.accept(operationId);
            return new Accepted(operationId, "REQUESTED");
        });
    }

    private void insertOperation(UUID operationId, UUID actorId, String kind, String rootId, String relativePath, String projectName,
                                 UUID agentId, UUID stateNamespaceId, String templateId, UUID workspaceId, UUID workspaceCopyId,
                                 Map<String, Object> packet, String key, String hash) {
        jdbc.update("""
            insert into project_operations(operation_id,actor_id,kind,agent_id,state_namespace_id,template_id,root_id,relative_path,
                project_name,workspace_id,workspace_copy_id,packet,idempotency_key,payload_hash,status,updated_at)
            values (?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,'REQUESTED',now())""",
            operationId, actorId, kind, agentId, stateNamespaceId, templateId, rootId, relativePath, projectName,
            workspaceId, workspaceCopyId, CommandIdempotency.json(packet), key, hash);
    }

    private String readStatus(UUID actorId, UUID operationId) {
        var rows = jdbc.query("select status from project_operations where operation_id=? and actor_id=?", (rs, n) -> rs.getString(1), operationId, actorId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }

    private Optional<Queued> queued(UUID operationId) {
        var rows = jdbc.query("""
            select operation_id,actor_id,kind,root_id,relative_path,project_name,agent_id,state_namespace_id,template_id,
                   workspace_id,workspace_copy_id,packet::text as packet,receipts::text as receipts
            from project_operations where operation_id=?""", QUEUED, operationId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private static final org.springframework.jdbc.core.RowMapper<Queued> QUEUED = (rs, n) -> new Queued(
        rs.getObject("operation_id", UUID.class), rs.getObject("actor_id", UUID.class), rs.getString("kind"), rs.getString("root_id"), rs.getString("relative_path"),
        rs.getString("project_name"), rs.getObject("agent_id", UUID.class), rs.getObject("state_namespace_id", UUID.class),
        rs.getString("template_id"), rs.getObject("workspace_id", UUID.class), rs.getObject("workspace_copy_id", UUID.class),
        rs.getString("packet"), rs.getString("receipts"));

    /** Proves the agent belongs to the actor and returns its fixed state namespace and template. */
    private AgentOwner owner(UUID actorId, UUID agentId) {
        var rows = jdbc.query("select state_namespace_id,template_id from agents where agent_id=? and actor_id=?",
            (rs, n) -> new AgentOwner(rs.getObject(1, UUID.class), rs.getString(2)), agentId, actorId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }

    private static String root(String rootId) {
        RequestLimits.text(rootId, 64);
        return rootId;
    }

    /** POSIX relative path: no leading slash, no backslash, no '.'/'..'/empty segment; '' is the root. */
    private static String relative(String path) {
        if (path == null || path.length() > MAX_RELATIVE_PATH || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (path.isEmpty()) return path;
        for (String segment : path.split("/", -1))
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return path;
    }

    /** One segment only: non-blank, bounded, and never {@code .}/{@code ..} or a path separator. */
    private static void folderName(String name) {
        RequestLimits.text(name, MAX_FOLDER_NAME);
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.equals(".") || name.equals(".."))
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }

    private static Instant instant(Timestamp timestamp) { return timestamp == null ? null : timestamp.toInstant(); }
}
