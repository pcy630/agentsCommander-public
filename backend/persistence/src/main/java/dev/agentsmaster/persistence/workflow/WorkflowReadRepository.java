package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.persistence.workflow.representation.RawEventStorageRow;
import dev.agentsmaster.persistence.workflow.representation.RawProfileStorageRow;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * BE-110 read only projection over the A v4 foundation and B3 command/mailbox tables.
 *
 * <p>This repository does not write, claim, dispatch or authorize commands. It reads the raw
 * representation columns exactly as stored (both the legacy JSONB columns and the bytes branch) so the
 * shared B-04 decoder, not this adapter, decides tag/branch/hash/UTF-8/schema validity. The expected
 * workflow scope for that decoder is the workflow row returned in the same repeatable-read
 * transaction as the Profile/event rows.
 */
public final class WorkflowReadRepository {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads;

    public record WorkflowRow(UUID hostId, UUID projectId, UUID workflowId, UUID goalId, UUID grantId,
                              UUID budgetScopeId, UUID predecessorId, String lifecycle, String outcome,
                              String phase, String recovery, boolean dispatchPaused, long entityRevision,
                              long workflowSeq, boolean grantActive, long activeCount) { }

    public record TaskRow(UUID taskId, String lifecycle, String outcome, long entityRevision,
                          long contractRevision, UUID currentAttemptId, String assignedRole) { }

    public record AttemptRow(UUID attemptId, UUID taskId, String lifecycle, String outcome, long entityRevision,
                             UUID bindingId, long bindingGeneration, UUID currentTurnId, boolean executionClosed) { }

    public record BindingRow(UUID bindingId, UUID actorId, UUID profileId, String role, long generation,
                             boolean active,UUID conversationId,UUID workspaceId,UUID executionContextId) {
        public BindingRow(UUID bindingId,UUID actorId,UUID profileId,String role,long generation,boolean active){this(bindingId,actorId,profileId,role,generation,active,null,null,null);}
    }

    public record DeliveryRow(UUID queueItemId, UUID logicalMessageId, UUID messageId, long messageRevision,
                              long queueRevision, long mailboxSeq, String queueState, String requestedMode,
                              String acceptanceMode) { }

    public record GapRow(long workflowSeq, String entityKind, UUID entityId, String reasonCode) { }
    public record EventBatch(UUID hostId, long highWater, List<RawEventStorageRow> events, List<GapRow> gaps, Set<UUID> trustedProjectionEvents) {
        public EventBatch(UUID hostId,long highWater,List<RawEventStorageRow> events,List<GapRow> gaps){this(hostId,highWater,events,gaps,Set.of());}
        public EventBatch {
            events = List.copyOf(events);
            gaps = List.copyOf(gaps);
            trustedProjectionEvents=Set.copyOf(trustedProjectionEvents);
        }
    }

    public record SnapshotData(WorkflowRow workflow, List<TaskRow> tasks, List<AttemptRow> attempts,
                               List<BindingRow> bindings, List<RawProfileStorageRow> profiles,
                               List<DeliveryRow> deliveries, List<RawEventStorageRow> deliveryEvents,
                               List<GapRow> gaps,List<RawEventStorageRow> projectionEvents,int preparedWorkspaceCount,int preparedTurnCount,
                               int candidateCount,int reviewCount) {
        public SnapshotData(WorkflowRow workflow,List<TaskRow> tasks,List<AttemptRow> attempts,List<BindingRow> bindings,List<RawProfileStorageRow> profiles,List<DeliveryRow> deliveries,List<RawEventStorageRow> deliveryEvents,List<GapRow> gaps){this(workflow,tasks,attempts,bindings,profiles,deliveries,deliveryEvents,gaps,List.of(),0,0,0,0);}
        public SnapshotData {
            Objects.requireNonNull(workflow);
            tasks = List.copyOf(tasks);
            attempts = List.copyOf(attempts);
            bindings = List.copyOf(bindings);
            profiles = List.copyOf(profiles);
            deliveries = List.copyOf(deliveries);
            deliveryEvents = List.copyOf(deliveryEvents);
            projectionEvents=List.copyOf(projectionEvents);
            gaps = List.copyOf(gaps);
        }
    }

    public WorkflowReadRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc);
        var template = new TransactionTemplate(Objects.requireNonNull(manager));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        template.setReadOnly(true);
        template.setTimeout(10);
        this.reads = template;
    }

    /**
     * Materializes all supported kinds in one REPEATABLE READ transaction. The returned lists are immutable
     * and are the only basis for every page of the corresponding snapshot.
     */
    public SnapshotData readSnapshot(UUID projectId, UUID workflowId) {
        Objects.requireNonNull(projectId);
        Objects.requireNonNull(workflowId);
        return reads.execute(status -> {
            WorkflowRow workflow = workflow(projectId, workflowId);
            List<TaskRow> tasks = jdbc.query("""
                select task_id,lifecycle,outcome,entity_revision,contract_revision,current_attempt_id,assigned_role
                from wf_task where workflow_id=? order by task_id
                """, (rs, n) -> new TaskRow(rs.getObject("task_id", UUID.class), rs.getString("lifecycle"),
                rs.getString("outcome"), rs.getLong("entity_revision"), rs.getLong("contract_revision"),
                rs.getObject("current_attempt_id", UUID.class), rs.getString("assigned_role")), workflowId);
            List<AttemptRow> attempts = jdbc.query("""
                select attempt_id,task_id,lifecycle,outcome,entity_revision,binding_id,binding_generation,
                       current_turn_id,execution_closed
                from wf_attempt where workflow_id=? order by attempt_id
                """, (rs, n) -> new AttemptRow(rs.getObject("attempt_id", UUID.class), rs.getObject("task_id", UUID.class),
                rs.getString("lifecycle"), rs.getString("outcome"), rs.getLong("entity_revision"),
                rs.getObject("binding_id", UUID.class), rs.getLong("binding_generation"),
                rs.getObject("current_turn_id", UUID.class), rs.getBoolean("execution_closed")), workflowId);
            List<BindingRow> bindings = jdbc.query("""
                select b.binding_id,b.actor_id,b.profile_id,b.role,b.generation,b.active,c.conversation_id,x.workspace_id,x.execution_context_id
                from wf_binding b left join wf_execution_context x on x.binding_id=b.binding_id and x.binding_generation=b.generation
                left join conversation c on c.conversation_id=x.conversation_id
                where b.workflow_id=? order by b.binding_id
                """, (rs, n) -> new BindingRow(rs.getObject("binding_id", UUID.class), rs.getObject("actor_id", UUID.class),
                rs.getObject("profile_id", UUID.class), rs.getString("role"), rs.getLong("generation"),
                rs.getBoolean("active"),rs.getObject("conversation_id",UUID.class),rs.getObject("workspace_id",UUID.class),rs.getObject("execution_context_id",UUID.class)), workflowId);
            List<RawProfileStorageRow> profiles = jdbc.query("""
                select profile_id,workflow_id,representation,harness,harness_version,model,acceptance_mode,
                       sanitized_facts::text as sanitized_facts_json,profile_bytes,profile_bytes_sha256
                from wf_profile_snapshot where workflow_id=? order by profile_id
                """, (rs, n) -> new RawProfileStorageRow(rs.getObject("profile_id", UUID.class),
                rs.getObject("workflow_id", UUID.class), rs.getString("representation"),
                rs.getString("harness"), rs.getString("harness_version"), rs.getString("model"),
                rs.getString("acceptance_mode"), rs.getString("sanitized_facts_json"),
                rs.getBytes("profile_bytes"), rs.getString("profile_bytes_sha256")), workflowId);
            List<DeliveryRow> deliveries = jdbc.query("""
                select q.queue_item_id,q.logical_message_id,q.message_id,m.message_revision,q.queue_revision,
                       q.mailbox_seq,q.queue_state,q.requested_mode,q.acceptance_mode
                from wf_queue_slot q
                join wf_logical_message l on l.logical_message_id=q.logical_message_id and l.workflow_id=q.workflow_id
                join wf_message_version m on m.message_id=q.message_id and m.logical_message_id=q.logical_message_id
                where q.workflow_id=? order by q.mailbox_seq,q.queue_item_id
                """, (rs, n) -> new DeliveryRow(rs.getObject("queue_item_id", UUID.class),
                rs.getObject("logical_message_id", UUID.class), rs.getObject("message_id", UUID.class),
                rs.getLong("message_revision"), rs.getLong("queue_revision"), rs.getLong("mailbox_seq"),
                rs.getString("queue_state"), rs.getString("requested_mode"), rs.getString("acceptance_mode")), workflowId);
            // A bytes event is PROFILE-only by storage constraint, so a DELIVERY entity always lives in
            // the JSONB branch; the value columns are selected raw and decoded by the shared entry.
            List<RawEventStorageRow> deliveryEvents = jdbc.query("""
                select distinct on (event_json #>> '{entity,value,queueItemId}')
                       workflow_id,workflow_seq,event_id,causation_id,created_at,payload_format,
                       payload_entity_kind,event_json::text as event_json,event_bytes,event_bytes_sha256
                from wf_event
                where workflow_id=? and payload_format='JSONB_V1' and payload_entity_kind is null
                  and event_json #>> '{entity,kind}'='DELIVERY'
                order by event_json #>> '{entity,value,queueItemId}', workflow_seq desc
                """, (rs, n) -> rawEvent(rs), workflowId);
            List<GapRow> gaps = gaps(workflowId);
            List<RawEventStorageRow> prepared=jdbc.query("""
                select workflow_id,workflow_seq,event_id,causation_id,created_at,payload_format,payload_entity_kind,
                    case when entity_kind='WORKFLOW' then jsonb_set(event_json,'{entity,value}',current_value)::text
                         else event_json::text end as event_json,event_bytes,event_bytes_sha256
                from (select distinct on (f.entity_kind,f.entity_id) e.*,f.entity_kind,v.current_value
                from wf_preparation_projection_fact f join wf_event e using(event_id)
                cross join lateral (select case when f.entity_kind in ('CANDIDATE','REVIEW')
                    then wf_quality_projection_value(f.workflow_id,f.entity_kind,f.entity_id)
                    else wf_preparation_projection_value(f.workflow_id,f.entity_kind,f.entity_id) end current_value) v
                where f.workflow_id=? and (
                    e.event_json#>'{entity,value}'=v.current_value or
                    (f.entity_kind='WORKFLOW' and
                        (e.event_json#>'{entity,value}')-'allowedActions'=v.current_value-'allowedActions'))
                order by f.entity_kind,f.entity_id,e.workflow_seq desc) latest order by workflow_seq
                """,(rs,n)->rawEvent(rs),workflowId);
            if (initialDraft(workflow)) {
                RawEventStorageRow initialized = initializedProjection(workflow, true);
                if (initialized != null && prepared.stream().noneMatch(row ->
                    "WORKFLOW".equals(JSON.readTree(row.eventJson()).path("entity").path("kind").asString()))) {
                    prepared.addFirst(initialized);
                }
            }
            int workspaces=jdbc.queryForObject("select count(*) from wf_execution_context where workflow_id=?",Integer.class,workflowId);
            int turns=jdbc.queryForObject("select count(*) from wf_turn t join wf_attempt a using(attempt_id) where a.workflow_id=?",
                Integer.class,workflowId);
            int candidates=jdbc.queryForObject("select count(*) from wf_quality_state where workflow_id=?",
                Integer.class,workflowId);
            int reviews=jdbc.queryForObject("select count(*) from wf_qa_assignment where workflow_id=? and review is not null",
                Integer.class,workflowId);
            return new SnapshotData(workflow, tasks, attempts, bindings, profiles, deliveries, deliveryEvents,
                gaps,prepared,workspaces,turns,candidates,reviews);
        });
    }

    /** Reads events strictly after a canonical decimal sequence, with one look-ahead row. */
    public EventBatch readEvents(UUID projectId, UUID workflowId, long afterSeq, int limit) {
        Objects.requireNonNull(projectId);
        Objects.requireNonNull(workflowId);
        if (afterSeq < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("invalid event read");
        return reads.execute(status -> {
            WorkflowRow workflow = workflow(projectId, workflowId);
            List<RawEventStorageRow> events = jdbc.query("""
                select workflow_id,workflow_seq,event_id,causation_id,created_at,payload_format,
                       payload_entity_kind,event_json::text as event_json,event_bytes,event_bytes_sha256
                from wf_event where workflow_id=? and workflow_seq>? order by workflow_seq limit ?
                """, (rs, n) -> rawEvent(rs), workflowId, afterSeq, limit + 1);
            Set<UUID> trusted = new HashSet<>(jdbc.queryForList(
                "select f.event_id from wf_preparation_projection_fact f join wf_event e using(event_id) where f.workflow_id=? and e.workflow_seq>? order by e.workflow_seq limit ?",
                UUID.class,workflowId,afterSeq,limit+1));
            if (afterSeq == 0 && !events.isEmpty() && events.getFirst().workflowSeq() == 1) {
                RawEventStorageRow initialized = initializedProjection(workflow, false);
                if (initialized != null) trusted.add(initialized.eventId());
            }
            return new EventBatch(workflow.hostId(), workflow.workflowSeq(), events, gapsAfter(workflowId, afterSeq),trusted);
        });
    }

    private static boolean initialDraft(WorkflowRow workflow) {
        return workflow.entityRevision() == 0 && workflow.workflowSeq() >= 1
            && "DRAFT".equals(workflow.lifecycle()) && "PREPARATION".equals(workflow.phase())
            && workflow.outcome() == null && "NONE".equals(workflow.recovery())
            && !workflow.dispatchPaused() && workflow.grantActive() && workflow.activeCount() == 0;
    }

    /**
     * CREATE persisted the immutable inbox receipt, seq-1 event and initialization outbox
     * together. An outbox marker alone cannot grant authority. Recheck the registered command
     * and the full producer output against independent scope and lineage facts. The source binds
     * the original durable payloads and identities, so physical tuple metadata is immaterial here.
     */
    private RawEventStorageRow initializedProjection(WorkflowRow workflow, boolean currentOnly) {
        List<InitializationSource> sources = jdbc.query("""
            select e.*, c.actor_id, c.canonical_command, c.payload_digest, c.receipt::text as command_receipt,
                   w.title, l.acceptance_reference,
                   exists (select 1 from wf_acceptance_requirement_set r
                           where r.project_id=w.project_id and r.goal_id=w.goal_id
                             and l.acceptance_reference='workflow-requirements:'||r.requirement_set_id::text||':'||r.requirements_digest)
                     as acceptance_registered
            from wf_workflow w
            join wf_host_installation h on h.singleton and h.host_id=w.host_id
            join wf_goal_lineage l on l.goal_id=w.goal_id and l.project_id=w.project_id
            join wf_authorization_grant g on g.grant_id=w.grant_id and g.project_id=w.project_id and g.goal_id=w.goal_id
            join wf_event e on e.workflow_id=w.workflow_id and e.workflow_seq=1
            join wf_outbox o on o.workflow_id=w.workflow_id and o.event_id=e.event_id
                            and o.effect_kind='WORKFLOW_INITIALIZED' and o.created_at=e.created_at
            join wf_command_inbox c on c.workflow_id=w.workflow_id and c.project_id=w.project_id
                                   and c.command_id=e.causation_id and c.command_type='CREATE_WORKFLOW'
                                   and c.actor_id::text=g.approved_by and c.persisted_at=e.created_at
            join wf_create_projection_source s
              on s.workflow_id=w.workflow_id and s.project_id=w.project_id and s.host_id=w.host_id
             and s.event_id=e.event_id and s.effect_id=o.effect_id and s.command_id=c.command_id
             and s.actor_id=c.actor_id and s.payload_digest=c.payload_digest
             and s.event_json=e.event_json and s.receipt=c.receipt
            where w.workflow_id=? and w.project_id=? and w.workflow_seq>=1
              and e.payload_format='JSONB_V1' and e.payload_entity_kind is null
              and e.event_bytes is null and e.event_bytes_sha256 is null
              and e.event_json #>> '{entity,kind}'='WORKFLOW'
            """, (rs,n) -> new InitializationSource(rawEvent(rs), rs.getObject("actor_id", UUID.class),
                rs.getString("canonical_command"), rs.getString("payload_digest"), rs.getString("command_receipt"),
                rs.getString("title"), rs.getString("acceptance_reference"), rs.getBoolean("acceptance_registered")),
            workflow.workflowId(), workflow.projectId());
        if (sources.size() != 1) return null;
        var source = sources.getFirst();
        var row = source.event();
        try {
            var command = WorkflowCommandInput.create(source.command().getBytes(StandardCharsets.UTF_8));
            if (!source.command().equals(command.canonicalCommand()) || !source.digest().equals(command.digest())
                || !row.causationId().equals(command.commandId()) || command.expectedEntityRevision() != 0
                || !workflow.projectId().equals(command.projectId()) || !command.title().equals(source.title())
                || !workflow.goalId().equals(command.goalId()) || !workflow.grantId().equals(command.grantId())
                || !workflow.budgetScopeId().equals(command.budgetId())) return null;
            JsonNode receipt = JSON.readTree(source.receipt());
            JsonNode persistedAt = receipt.path("persistedAt");
            if (!persistedAt.isString()) return null;
            Instant instant = Instant.parse(persistedAt.asString());
            // Old CREATE transactions used nanosecond JSON and PostgreSQL rounded the row to microseconds.
            if (!instant.plusNanos(500).truncatedTo(ChronoUnit.MICROS).equals(row.occurredAt())
                || !receipt.equals(JSON.valueToTree(WorkflowMailboxStore.createReceipt(
                    workflow.hostId(), workflow.projectId(), workflow.workflowId(), command, instant)))) return null;
            JsonNode event = JSON.readTree(row.eventJson());
            String pending = "pending:goal-acceptance:" + workflow.goalId();
            if (currentOnly) {
                return matchesCreateEvent(workflow, source, event, instant, source.acceptanceReference()) ? row : null;
            }
            // Fresh lineages always start pending. A successor can inherit either the old
            // unresolved reference or an already resolved one. Preparation may resolve it later.
            if (workflow.predecessorId() == null) {
                return matchesCreateEvent(workflow, source, event, instant, pending) ? row : null;
            }
            if (matchesCreateEvent(workflow, source, event, instant, source.acceptanceReference())
                || (source.acceptanceRegistered() && matchesCreateEvent(workflow, source, event, instant, pending))) return row;
            return null;
        } catch (WorkflowCommandInput.Failure | JacksonException | DateTimeParseException invalid) {
            return null;
        }
    }

    private static boolean matchesCreateEvent(WorkflowRow workflow, InitializationSource source,
                                              JsonNode event, Instant instant, String acceptanceReference) {
        RawEventStorageRow row = source.event();
        return event.equals(JSON.readTree(WorkflowMailboxStore.createdEvent(workflow.hostId(), workflow.projectId(),
            workflow.workflowId(), workflow.goalId(), workflow.grantId(), workflow.budgetScopeId(), workflow.predecessorId(),
            source.actor(), row.causationId(), row.eventId(), instant, acceptanceReference)));
    }

    private record InitializationSource(RawEventStorageRow event, UUID actor, String command, String digest,
                                        String receipt, String title, String acceptanceReference,
                                        boolean acceptanceRegistered) { }

    /** Used before serving a cached snapshot page, so old pages cannot outlive a later projection gap. */
    public boolean hasGapsAfter(UUID projectId, UUID workflowId, long sequence) {
        Objects.requireNonNull(projectId);
        Objects.requireNonNull(workflowId);
        if (sequence < 0) throw new IllegalArgumentException("invalid sequence");
        return Boolean.TRUE.equals(reads.execute(status -> {
            workflow(projectId, workflowId);
            return !gapsAfter(workflowId, sequence).isEmpty();
        }));
    }

    private List<GapRow> gaps(UUID workflowId) {
        if (!hasGapJournal()) return List.of();
        return jdbc.query("""
            select workflow_seq,entity_kind,entity_id,reason_code
            from wf_projection_gap where workflow_id=? order by workflow_seq
            """, (rs, n) -> new GapRow(rs.getLong("workflow_seq"), rs.getString("entity_kind"),
            rs.getObject("entity_id", UUID.class), rs.getString("reason_code")), workflowId);
    }

    private List<GapRow> gapsAfter(UUID workflowId, long afterSeq) {
        if (!hasGapJournal()) return List.of();
        return jdbc.query("""
            select workflow_seq,entity_kind,entity_id,reason_code
            from wf_projection_gap where workflow_id=? and workflow_seq>? order by workflow_seq
            """, (rs, n) -> new GapRow(rs.getLong("workflow_seq"), rs.getString("entity_kind"),
            rs.getObject("entity_id", UUID.class), rs.getString("reason_code")), workflowId, afterSeq);
    }

    private boolean hasGapJournal() {
        Boolean present = jdbc.queryForObject("select to_regclass('wf_projection_gap') is not null", Boolean.class);
        return Boolean.TRUE.equals(present);
    }

    private static RawEventStorageRow rawEvent(ResultSet rs) throws SQLException {
        return new RawEventStorageRow(rs.getObject("workflow_id", UUID.class), rs.getLong("workflow_seq"),
            rs.getObject("event_id", UUID.class), rs.getObject("causation_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(), rs.getString("payload_format"),
            rs.getString("payload_entity_kind"), rs.getString("event_json"),
            rs.getBytes("event_bytes"), rs.getString("event_bytes_sha256"));
    }

    private WorkflowRow workflow(UUID projectId, UUID workflowId) {
        List<WorkflowRow> rows = jdbc.query("""
            select w.host_id,w.project_id,w.workflow_id,w.goal_id,w.grant_id,w.budget_scope_id,w.predecessor_id,
                   w.lifecycle,w.outcome,w.phase,w.recovery,w.dispatch_paused,w.entity_revision,w.workflow_seq,g.state
            from wf_workflow w
            join wf_authorization_grant g on g.grant_id=w.grant_id and g.project_id=w.project_id and g.goal_id=w.goal_id
            where w.workflow_id=? and w.project_id=? and w.deleted_at is null
            """, (rs, n) -> new WorkflowRow(rs.getObject("host_id", UUID.class), rs.getObject("project_id", UUID.class),
            rs.getObject("workflow_id", UUID.class), rs.getObject("goal_id", UUID.class), rs.getObject("grant_id", UUID.class),
            rs.getObject("budget_scope_id", UUID.class), rs.getObject("predecessor_id", UUID.class),
            rs.getString("lifecycle"), rs.getString("outcome"), rs.getString("phase"), rs.getString("recovery"),
            rs.getBoolean("dispatch_paused"), rs.getLong("entity_revision"), rs.getLong("workflow_seq"),
            "ACTIVE".equals(rs.getString("state")), activeCount(workflowId)), workflowId, projectId);
        if (rows.isEmpty()) throw new NotFound();
        return rows.getFirst();
    }

    /**
     * Real native facts, not attempt/display-state guesses. A turn fixes the run id before native admit, so
     * a missing task_run row contributes zero; RUNNING/WAITING/STOPPING count, and an ENDED run without a
     * stop confirmation still counts.
     */
    private long activeCount(UUID workflowId) {
        Long count = jdbc.queryForObject("""
            select count(distinct a.attempt_id)
            from wf_turn t
            join wf_attempt a on a.attempt_id=t.attempt_id and a.workflow_id=?
            join task_run r on r.run_id=t.run_id
            where r.started_at is not null
              and (r.state in ('RUNNING','WAITING','STOPPING')
                   or (r.state='ENDED' and r.stopped_at is null))
            """, Long.class, workflowId);
        return count == null ? 0 : count;
    }

    public static final class NotFound extends RuntimeException {
        public NotFound() { super("NOT_FOUND"); }
    }
}
