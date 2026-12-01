package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.*;
import java.util.UUID;
import java.util.List;
import java.util.HashSet;
import dev.agentsmaster.domain.TaskState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

public final class CommandRepository {
    public record PendingSubmission(UUID commandId, UUID taskId) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final EventWriter events;
    public CommandRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { this(jdbc, transactions, new JdbcEventWriter(jdbc)); }
    public CommandRepository(JdbcTemplate jdbc, TransactionTemplate transactions, EventWriter events) { this.jdbc = jdbc; this.transactions = transactions; this.events = events; }
    /** Bounded Runner candidates; the caller holds its scheduling transaction lock. */
    public List<PendingSubmission> pendingSubmissions() {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Command candidates require the scheduling transaction");
        return jdbc.query("select command_id,task_id from commands where operation='submit' and status='queued' and next_dispatch_at<=now() order by next_dispatch_at,created_at,command_id limit 128",
            (rs,n) -> new PendingSubmission(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)));
    }
    public SubmitReceipt submit(UUID actorId, UUID sessionId, String key, SubmitTaskRequest request) {
        RequestLimits.id(actorId); RequestLimits.id(sessionId); RequestLimits.key(key);
        if (request == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.text(request.text(), 100_000);
        if (request.attachmentIds().size() > ArtifactRepository.MAX_ATTACHMENTS || new HashSet<>(request.attachmentIds()).size() != request.attachmentIds().size())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        ExecutionConfig choice = request.execution();
        // The digest identity is what the CALLER supplied (requestedModelId + approvalMode), never the
        // resolved values, so a directory refresh cannot change the identity of an accepted request.
        // A legacy client keeps the untouched submit-v1 digest so its previously accepted replay still hits.
        String canonical = choice == null
            ? CommandIdempotency.json(List.of("submit-v1", sessionId.toString(), request.text(), request.attachmentIds()))
            : CommandIdempotency.json(List.of("submit-v2", sessionId.toString(), request.text(), request.attachmentIds(),
                choice.requestedModelId(), choice.approvalMode()));
        return transactions.execute(status -> {
            // Authorization precedes replay: possession of a key cannot disclose another actor's receipt.
            var sessions = jdbc.query("select s.workspace_copy_id,s.state_namespace_id,s.agent_id from sessions s join workspace_copies w on w.workspace_copy_id=s.workspace_copy_id and w.actor_id=s.actor_id where s.session_id=? and s.actor_id=? for update of s", (rs, index) -> List.of(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)), sessionId, actorId);
            if (sessions.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            // Accepted replay must stay ahead of every mutable capacity/TTL/readiness check: a 24h retry
            // of the same canonical request still returns the original receipt and pinned content.
            var existing = CommandIdempotency.lockAndFind(jdbc, actorId, "submit", key, CommandIdempotency.hash(canonical));
            if (existing != null) return new SubmitReceipt(existing.taskId(), existing.commandId(), TaskState.QUEUED);
            // A legacy client that never accepted this key is refused rather than silently given today's
            // default policy; the user must refresh and pick a real model + approval mode.
            if (choice == null) throw new RepositoryException(ErrorCode.EXECUTION_CONFIG_REQUIRED);
            var resource = sessions.getFirst();
            // The frozen configuration comes from the request, not from a measured capability snapshot:
            // an explicit model is passed through and "native-default" freezes no model at all (T1.7).
            var resolved = new FrozenExecutionResolver(jdbc)
                .resolve(actorId, resource.get(2), resource.get(0), choice.requestedModelId(), choice.approvalMode())
                .orElseThrow(() -> new RepositoryException(ErrorCode.EXECUTION_MODEL_UNAVAILABLE));
            var nativeConfig = resolved.nativeConfig();
            // The frozen config is stored as its full envelope so the reader rebuilds the exact record.
            var configJson = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                .put("templateId", nativeConfig.templateId())
                .put("protocol", nativeConfig.protocol())
                .put("mappingVersion", nativeConfig.mappingVersion())
                .set("values", nativeConfig.values());
            // The legacy Codex columns stay populated from the same frozen config so pre-V15 readers
            // (sessionSpec, the contradiction check) keep one source of truth; another template leaves
            // them null instead of wearing Codex values it does not have.
            String codexPolicy = dev.agentsmaster.adapter_api.ExecutionPolicyMappings.codexApprovalPolicy(nativeConfig).orElse(null);
            String codexSandbox = dev.agentsmaster.adapter_api.ExecutionPolicyMappings.codexSandbox(nativeConfig).orElse(null);
            jdbc.execute("select pg_advisory_xact_lock(74192253)");
            if(jdbc.queryForObject("select count(*) from tasks",Integer.class)>=4096)throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
            // Mutable readiness admits new work; it cannot replace a durable accepted result.
            int ready = jdbc.queryForObject("select count(*) from workspace_copies where workspace_copy_id=? and actor_id=? and status='ready'", Integer.class, resource.get(0), actorId);
            if (ready != 1) throw new RepositoryException(ErrorCode.NOT_FOUND);
            // Artifact rows are locked in UUID order after the session/capacity locks and validated as
            // owned, ATTACHMENT, READY, unexpired and bounded, preserving the client's original order.
            var attachments = new ArtifactRepository(jdbc, transactions)
                .validateForSubmitLocked(actorId, sessionId, resource.get(0), request.attachmentIds());
            UUID task = UUID.randomUUID(), command = UUID.randomUUID();
            boolean mayWrite = !choice.approvalMode().equals("read-only");
            jdbc.update("""
                insert into tasks(task_id,actor_id,session_id,workspace_copy_id,state_namespace_id,text,may_write,attachment_manifest,
                    execution_requested_model_id,execution_resolved_model,execution_approval_mode,execution_native_approval_policy,
                    execution_native_sandbox,execution_capability_revision,execution_legacy,
                    execution_template_id,execution_template_mapping_version,execution_native_config)
                values (?,?,?,?,?,?,?,cast(? as jsonb),?,?,?,?,?,?,false,?,?,cast(? as jsonb))""",
                task, actorId, sessionId, resource.get(0), resource.get(1), request.text(), mayWrite, manifest(attachments),
                choice.requestedModelId(), resolvedModel(choice, resolved), choice.approvalMode(), codexPolicy,
                codexSandbox, resolved.capabilityRevision(),
                nativeConfig.templateId(), nativeConfig.mappingVersion(), configJson.toString());
            for (int ordinal = 0; ordinal < attachments.size(); ordinal++)
                jdbc.update("insert into task_attachments(task_id,actor_id,artifact_id,ordinal) values (?,?,?,?)",
                    task, actorId, attachments.get(ordinal).artifactId(), ordinal);
            // Accepting a prompt is a real use of the session, and the first accepted prompt names it.
            // Both writes live in this transaction and the session row is already locked, so a failed or
            // racing submit can never publish half a title or a usage time without its task.
            String title = jdbc.queryForObject("select session_title(?)", String.class, request.text());
            jdbc.update("""
                update sessions set last_used_at=greatest(last_used_at,now()),title=coalesce(title,?),title_source=coalesce(title_source,cast(? as text))
                where session_id=? and actor_id=?""",
                title, title == null ? null : "AUTO", sessionId, actorId);
            CommandIdempotency.insert(jdbc, command, actorId, "submit", key, canonical, task, null);
            events.append(queuedEvent(sessionId, task, command, "submit"));
            return new SubmitReceipt(task, command, TaskState.QUEUED);
        });
    }
    /** Ordered immutable display manifest; content pins live in task_attachments. Written exactly once. */
    private static String manifest(List<ArtifactView> attachments) {
        var array = tools.jackson.databind.json.JsonMapper.builder().build().createArrayNode();
        for (ArtifactView view : attachments) {
            array.addObject()
                .put("artifactId", view.artifactId().toString())
                .put("displayName", view.displayName())
                .put("sha256", view.sha256())
                .put("sizeBytes", view.sizeBytes())
                .put("mime", view.mime());
        }
        return array.toString();
    }
    public CommandReceipt cancel(UUID actorId, UUID taskId, String key) {
        RequestLimits.id(actorId); RequestLimits.id(taskId); RequestLimits.key(key);
        String canonical = CommandIdempotency.json(List.of("cancel-v1", taskId.toString()));
        return transactions.execute(status -> {
            var task = new TaskRepository(jdbc).get(actorId, taskId);
            jdbc.query("select session_id from sessions where session_id=? and actor_id=? for update", rs -> {}, task.sessionId(), actorId);
            jdbc.query("select task_id from tasks where task_id=? and actor_id=? for update", rs -> {}, taskId, actorId);
            task = new TaskRepository(jdbc).get(actorId, taskId);
            var existing = CommandIdempotency.lockAndFind(jdbc, actorId, "cancel", key, CommandIdempotency.hash(canonical));
            if (existing != null) return new CommandReceipt(existing.commandId(), existing.status());
            var previous=jdbc.query("select command_id,status from commands where actor_id=? and task_id=? and operation='cancel' order by created_at,command_id limit 1",(rs,n)->new CommandReceipt(rs.getObject(1,UUID.class),rs.getString(2)),actorId,taskId);
            if(!previous.isEmpty()){var original=previous.getFirst();CommandIdempotency.alias(jdbc,actorId,"cancel",key,original.commandId(),CommandIdempotency.hash(canonical));return original;}
            if (List.of(TaskState.SUCCEEDED, TaskState.FAILED, TaskState.CANCELLED, TaskState.INTERRUPTED).contains(task.state()))
                throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            UUID command = UUID.randomUUID();
            CommandIdempotency.insert(jdbc, command, actorId, "cancel", key, canonical, taskId, null);
            events.append(queuedEvent(task.sessionId(), taskId, command, "cancel"));
            return new CommandReceipt(command, "queued");
        });
    }
    /**
     * The model this task is recorded as running: the resolved native id, or the reserved request token
     * when the user asked for the CLI's own default.
     *
     * <p>Since T1.7 a {@code native-default} task deliberately resolves to <em>no</em> native model, while
     * V15's {@code tasks_execution_frozen_complete} requires this column to be non-null for every
     * non-legacy task. Writing the token keeps both true: the row says "no model was chosen" in the only
     * way this frozen vocabulary allows, instead of inventing an id or relaxing a constraint on a table
     * the refactor is retiring.
     */
    private static String resolvedModel(ExecutionConfig choice, FrozenExecutionResolver.Resolution resolved) {
        return resolved.nativeModel() != null ? resolved.nativeModel() : choice.requestedModelId();
    }
    private static EventDraft queuedEvent(UUID session, UUID task, UUID command, String operation) {
        var payload = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode().put("commandId", command.toString());
        if (operation.equals("submit")) payload.put("state", "queued");
        else payload.put("operation", operation).put("status", "queued");
        return new EventDraft(UUID.randomUUID(), null, null, session, task, operation.equals("submit") ? "task.queued" : "command.queued", java.time.Instant.now(), 1, "server", payload);
    }
}
