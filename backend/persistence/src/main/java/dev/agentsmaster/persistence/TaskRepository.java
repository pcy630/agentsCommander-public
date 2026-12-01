package dev.agentsmaster.persistence;

import java.util.UUID;
import dev.agentsmaster.domain.TaskState;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.EffectiveExecution;
import dev.agentsmaster.adapter_api.TaskStateCodec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.Timestamp;
import java.time.Instant;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class TaskRepository {
    public record Task(UUID taskId, UUID sessionId, TaskState state, long version, long runtimeEpoch) {}
    /**
     * The frozen execution preferences of one task. {@code legacy} is true when the task predates the
     * frozen-config columns (or was inserted without them); a legacy task keeps the adapter's documented
     * native default and is never reinterpreted with a current default model. {@code templateId},
     * {@code templateMappingVersion} and {@code nativeConfig} carry the template-frozen native
     * configuration; they are null for a legacy row and populated by the enqueue transaction otherwise.
     */
    public record FrozenExecution(String requestedModelId, String resolvedModel, String approvalMode,
                                  String nativeApprovalPolicy, String nativeSandbox, String capabilityRevision,
                                  boolean legacy, String templateId, Integer templateMappingVersion,
                                  dev.agentsmaster.adapter_api.NativeExecutionConfig nativeConfig) {
        /** Legacy seven-field form for callers that have not adopted template attribution yet. */
        public FrozenExecution(String requestedModelId, String resolvedModel, String approvalMode,
                               String nativeApprovalPolicy, String nativeSandbox, String capabilityRevision,
                               boolean legacy) {
            this(requestedModelId, resolvedModel, approvalMode, nativeApprovalPolicy, nativeSandbox,
                capabilityRevision, legacy, null, null, null);
        }
    }
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private static final RowMapper<Task> ROW = (rs, index) -> new Task(rs.getObject("task_id", UUID.class), rs.getObject("session_id", UUID.class), TaskStateCodec.fromWire(rs.getString("state")), rs.getLong("version"), rs.getLong("runtime_epoch"));
    public TaskRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    /** Caller transaction couples the domain decision, CAS and normalized server event. */
    public void transition(UUID actorId, UUID taskId, dev.agentsmaster.domain.TaskSignal signal, EventWriter events) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Task transition requires a caller transaction");
        var original = get(actorId, taskId);
        jdbc.query("select session_id from sessions where session_id=? and actor_id=? for update", rs -> {}, original.sessionId(), actorId);
        var locked = jdbc.query("select task_id from tasks where task_id=? and actor_id=? and session_id=? for update",
            (rs,n) -> rs.getObject(1,UUID.class), taskId, actorId, original.sessionId());
        if (locked.isEmpty()) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        var before = get(actorId, taskId);
        var next = new dev.agentsmaster.domain.TaskStateMachine().decide(
            new dev.agentsmaster.domain.TaskSnapshot(taskId, before.state(), before.version(), before.runtimeEpoch()), signal);
        long version = Math.incrementExact(before.version());
        if (jdbc.update("update tasks set state=?,version=? where task_id=? and actor_id=? and version=? and runtime_epoch=?",
            TaskStateCodec.toWire(next.nextState()), version, taskId, actorId, before.version(), signal.runtimeEpoch()) != 1)
            throw new IllegalStateException("Task version changed");
        var payload = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
            .put("state", TaskStateCodec.toWire(next.nextState())).put("version", version);
        // A server-side failure may carry a bounded detail code; native transitions never set one.
        if (signal.detailCode() != null) payload.put("detail", signal.detailCode());
        events.append(new EventDraft(UUID.randomUUID(), null, null, before.sessionId(), taskId, "task.state", java.time.Instant.now(), 1, "server", payload));
    }
    public Task get(UUID actorId, UUID taskId) {
        RequestLimits.id(actorId); RequestLimits.id(taskId);
        var rows = jdbc.query("select task_id,session_id,state,version,runtime_epoch from tasks where actor_id=? and task_id=?", ROW, actorId, taskId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }
    /** Actor-scoped read of the frozen execution preferences; a missing task is NOT_FOUND. */
    public FrozenExecution frozenExecution(UUID actorId, UUID taskId) {
        RequestLimits.id(actorId); RequestLimits.id(taskId);
        var rows = jdbc.query("""
            select execution_requested_model_id,execution_resolved_model,execution_approval_mode,
                   execution_native_approval_policy,execution_native_sandbox,execution_capability_revision,execution_legacy,
                   execution_template_id,execution_template_mapping_version,execution_native_config::text
            from tasks where actor_id=? and task_id=?""",
            (rs, index) -> new FrozenExecution(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7),
                rs.getString(8), rs.getObject(9) == null ? null : rs.getInt(9), nativeConfig(rs.getString(10))),
            actorId, taskId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }

    /** Parses the frozen native config; a null column stays null and a malformed one is never coerced. */
    public static dev.agentsmaster.adapter_api.NativeExecutionConfig nativeConfig(String json) {
        if (json == null || json.isBlank()) return null;
        JsonNode values = JSON.readTree(json);
        return new dev.agentsmaster.adapter_api.NativeExecutionConfig(
            values.path("templateId").asString(""), values.path("protocol").asString(""),
            values.path("mappingVersion").asInt(0), values.get("values"));
    }
    /**
     * Persists the observed execution receipt for one task. Written before the turn body is sent so an
     * interruption cannot lose it; only the observed values are stored, never an invented successor.
     */
    public void recordEffective(UUID actorId, UUID taskId, EffectiveExecution effective, String rawJson) {
        RequestLimits.id(actorId); RequestLimits.id(taskId);
        if (effective == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (jdbc.update("update tasks set execution_effective=cast(? as jsonb),execution_observed_at=? where actor_id=? and task_id=?",
            rawJson, effective.observedAt() == null ? null : Timestamp.from(effective.observedAt()), actorId, taskId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
    }
    /**
     * The native start/resume receipt the Runner actually observed for one task, or {@code null} when
     * none was recorded (every legacy task, and any task whose turn never reached a verified start).
     * Only the observed values are returned: an absent native field stays null instead of being
     * back-filled from the request, so a caller cannot mistake "unverified" for "matched".
     */
    public EffectiveExecution effectiveExecution(UUID actorId, UUID taskId) {
        RequestLimits.id(actorId); RequestLimits.id(taskId);
        var rows = jdbc.query("select execution_effective::text from tasks where actor_id=? and task_id=?",
            (rs, index) -> rs.getString(1), actorId, taskId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        String json = rows.getFirst();
        if (json == null || json.isBlank()) return null;
        JsonNode observed = JSON.readTree(json);
        String observedAt = observedText(observed, "observedAt");
        java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
        JsonNode recordedSources = observed.get("verificationSources");
        if (recordedSources != null && recordedSources.isObject()) {
            recordedSources.properties().forEach(entry -> {
                if (entry.getValue().isString()) sources.put(entry.getKey(), entry.getValue().asString());
            });
        }
        return new EffectiveExecution(observedText(observed, "effectiveModel"), observedText(observed, "effectiveApprovalPolicy"),
            observedText(observed, "effectiveSandbox"), observed.path("verified").asBoolean(false),
            observedAt == null ? null : Instant.parse(observedAt), observedText(observed, "templateId"),
            sources);
    }
    /** A JSON null and an absent field are both "not observed"; neither is turned into a default. */
    private static String observedText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
    public Page<Task> list(UUID actorId, UUID sessionId, String cursor, int limit) {
        RequestLimits.id(actorId); RequestLimits.id(sessionId); RequestLimits.page(limit);
        if (jdbc.queryForObject("select count(*) from sessions where session_id=? and actor_id=?", Integer.class, sessionId, actorId) != 1)
            throw new RepositoryException(ErrorCode.NOT_FOUND);
        String scope = "tasks/" + sessionId;
        UUID last = PageCursor.decode(actorId, scope, cursor);
        var rows = last == null
            ? jdbc.query("select task_id,session_id,state,version,runtime_epoch from tasks where actor_id=? and session_id=? order by task_id limit ?", ROW, actorId, sessionId, limit + 1)
            : jdbc.query("select task_id,session_id,state,version,runtime_epoch from tasks where actor_id=? and session_id=? and task_id>? order by task_id limit ?", ROW, actorId, sessionId, last, limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return new Page<>(items, more ? PageCursor.encode(actorId, scope, items.getLast().taskId()) : null);
    }
}
