package dev.agentsmaster.persistence.workflow;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import dev.agentsmaster.persistence.workflow.representation.DecodedSnapshotEntity;
import dev.agentsmaster.persistence.workflow.representation.EventDecodeResult;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.FrozenWorkflowRepresentationDecoder;
import dev.agentsmaster.persistence.workflow.representation.ProfileDecodeResult;
import dev.agentsmaster.persistence.workflow.representation.RawEventStorageRow;
import dev.agentsmaster.persistence.workflow.representation.RawProfileStorageRow;
import dev.agentsmaster.persistence.workflow.representation.WorkflowRepresentationDecoder;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure;
import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Durable BE-102 command/message transaction. Does not admit or dispatch a native run. */
public final class WorkflowMailboxStore {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final WorkflowRepresentationDecoder DECODER = new FrozenWorkflowRepresentationDecoder();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Runnable wake;
    private final WorkflowFormatGateRepository gates;
    private final WorkflowWriterContext writerContext;
    private final HostSessionAuthority authority;
    private final DataSource dataSource;
    private final WorkflowInboxCapacity capacity;
    public record HostPolicy(boolean featureEnabled, boolean qualified) { }
    /** Current feature intent for registration only; never a Profile qualification or send right. */
    public record RegistrationPolicy(boolean featureEnabled) { }
    /** Created only from the server authentication filter; never from client identity fields. */
    public record HostPrincipal(UUID actorId,long credentialGeneration,String sessionId,long expiresAtEpochMillis) {
        public HostPrincipal { Objects.requireNonNull(actorId); Objects.requireNonNull(sessionId); }
        @Override public String toString() { return "HostPrincipal[actorId="+actorId+", sessionId=<redacted>]"; }
    }
    public record Receipt(int schemaVersion, UUID hostId, UUID projectId, UUID workflowId, UUID commandId,
                          String commandType, String payloadDigest, String status, String persistedAt,
                          String entityRevision, String workflowSeq, UUID messageId, UUID queueItemId, String receiptUrl,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) UUID successorWorkflowId) {
        public Receipt(int version,UUID host,UUID project,UUID workflow,UUID command,String type,String digest,
                       String status,String at,String revision,String seq,UUID message,UUID queue,String url) {
            this(version,host,project,workflow,command,type,digest,status,at,revision,seq,message,queue,url,null);
        }
    }
    public record PendingEffect(UUID effectId, UUID workflowId, UUID eventId, String kind) { }
    public record PendingControl(UUID projectId,UUID effectId,UUID workflowId,UUID eventId,UUID commandId,String type,String reason) { }
    public record Withdrawal(UUID queueItemId, UUID eventId, String queueRevision) { }
    public static final class Conflict extends RuntimeException {
        private final String reason, receiptUrl;
        private final Long revision;
        public Conflict(String reason,Long revision,String receiptUrl) { super(reason); this.reason=reason; this.revision=revision; this.receiptUrl=receiptUrl; }
        public String reason() { return reason; }
        public Long revision() { return revision; }
        public String receiptUrl() { return receiptUrl; }
    }
    public WorkflowMailboxStore(JdbcTemplate jdbc,TransactionTemplate transactions,Runnable wake) {
        this(jdbc,transactions,wake,null,null,null);
    }

    /** Gate-less legacy test construction with real authority verification. */
    public WorkflowMailboxStore(JdbcTemplate jdbc,TransactionTemplate transactions,Runnable wake,
                                HostSessionAuthority authority) {
        this(jdbc,transactions,wake,null,null,authority);
    }
    /**
     * Production wiring: every writer takes the format gate SHARE in the same transaction after
     * lifecycle/session checks and before any workflow/queue lock. {@code null} gates preserves the
     * legacy test-only construction; it is not a deployment mode. The settings are a startup-fixed
     * process configuration, never current DB values.
     */
    public WorkflowMailboxStore(JdbcTemplate jdbc,TransactionTemplate transactions,Runnable wake,
                                WorkflowFormatGateRepository gates,WorkflowWriterContext writerContext) {
        this(jdbc,transactions,wake,gates,writerContext,null);
    }

    /**
     * Production wiring additionally supplies the real A03 verifier. Every command transaction runs
     * lifecycle, the server-session authority check (admin/session/attributes), the installation lock,
     * then the format gate, before any workflow/queue lock. A null authority is test/legacy-only.
     */
    public WorkflowMailboxStore(JdbcTemplate jdbc,TransactionTemplate transactions,Runnable wake,
                                WorkflowFormatGateRepository gates,WorkflowWriterContext writerContext,
                                HostSessionAuthority authority) {
        this(jdbc,transactions,wake,gates,writerContext,authority,
            new WorkflowInboxCapacity(WorkflowInboxCapacity.Limits.defaults(),List.of()));
    }
    public WorkflowMailboxStore(JdbcTemplate jdbc,TransactionTemplate transactions,Runnable wake,
                                WorkflowFormatGateRepository gates,WorkflowWriterContext writerContext,
                                HostSessionAuthority authority,WorkflowInboxCapacity capacity) {
        this.capacity=Objects.requireNonNull(capacity);
        this.jdbc=Objects.requireNonNull(jdbc); this.transactions=Objects.requireNonNull(transactions);
        this.wake=Objects.requireNonNull(wake); this.gates=gates; this.writerContext=writerContext;
        this.authority=authority; this.dataSource=jdbc.getDataSource();
        if (gates!=null && writerContext==null)
            throw new IllegalArgumentException("workflow writer context is required with a gate repository");
    }

    /** Actual two-phase preparation consumer: all files/provider checks precede the aggregate transaction. */
    public interface PrepareConsumer {
        SingleDeveloperTemplateService.Inputs prepareOutside(UUID project,UUID workflow,WorkflowCommandInput.Prepare command);
        default SingleDeveloperTemplateService.Prepared repair(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,
                SingleDeveloperTemplateService.Inputs inputs,UUID defect,tools.jackson.databind.JsonNode facts) {
            throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
        }
        SingleDeveloperTemplateService.Prepared apply(WorkflowPreparationScope scope,UUID workflow,WorkflowCommandInput.Prepare command,SingleDeveloperTemplateService.Inputs prepared);
    }
    public Receipt prepare(UUID project,UUID workflow,HostPrincipal principal,WorkflowCommandInput.Prepare command,
                           java.util.function.Supplier<HostPolicy> policySupplier,AuthenticatedServerSessionRef session,PrepareConsumer consumer){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new Conflict("STORAGE_UNAVAILABLE",null,null);
        // Replay is resolved before capability, revision, files or consumer readiness, including after disable.
        Receipt replay=transactions.execute(status->{var scope=prepareScope(project,workflow,principal,session);
            commandLock(project,workflow,principal.actorId(),command.commandId());Receipt old=preparedReceipt(project,workflow,principal.actorId(),command);if(old!=null)return old;
            long revision=lockActiveRevision(project,workflow);
            if(revision!=command.expectedEntityRevision())throw new Conflict("VERSION_CONFLICT",revision,null);return null;});
        if(replay!=null)return replay;
        HostPolicy policy=Objects.requireNonNull(policySupplier.get());
        if(!policy.featureEnabled()||consumer==null)throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
        // The concrete consumer checks same-workflow Profile/workspace scope, then exact Q and physical facts.
        var inputs=consumer.prepareOutside(project,workflow,command);
        if(!policy.qualified())throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
        return transactions.execute(status->{var scope=prepareScope(project,workflow,principal,session);
            commandLock(project,workflow,principal.actorId(),command.commandId());Receipt old=preparedReceipt(project,workflow,principal.actorId(),command);if(old!=null)return old;
            lockActiveRevision(project,workflow);
            SingleDeveloperTemplateService.Prepared prepared;
            try{prepared=consumer.apply(scope,workflow,command,inputs);scope.require(workflow);}
            catch(IllegalStateException integrity){throw new Conflict("STORAGE_UNAVAILABLE",null,null);}
            Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            String url="/api/projects/"+project+"/workflows/"+workflow+"/commands/"+command.commandId();
            Receipt result=new Receipt(1,scope.lease.gate().hostId(),project,workflow,command.commandId(),"PREPARE_AND_ACTIVATE_WORKFLOW",command.digest(),"PERSISTED",now.toString(),Long.toString(prepared.workflowRevision()),Long.toString(prepared.workflowSequence()),null,null,url);
            jdbc.update("insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,payload_digest,receipt,persisted_at) values(?,?,?,?,'PREPARE_AND_ACTIVATE_WORKFLOW',?,?,cast(? as jsonb),?)",principal.actorId(),project,workflow,command.commandId(),command.canonicalCommand(),command.digest(),JSON.writeValueAsString(result),java.sql.Timestamp.from(now));
            // No eligibility outbox or wake: the user sends POST_MESSAGE separately.
            return result;
        });
    }
    private WorkflowPreparationScope prepareScope(UUID project,UUID workflow,HostPrincipal principal,AuthenticatedServerSessionRef session){
        if(authority==null||gates==null||writerContext==null)throw new Conflict("STORAGE_UNAVAILABLE",null,null);
        try{var scope=WorkflowPreparationScope.begin(jdbc,project,authority,session,gates,writerContext);
            if(!scope.actorId().equals(principal.actorId())||scope.credentialGeneration()!=principal.credentialGeneration())throw new Conflict("UNAUTHENTICATED",null,null);
            scope.require(workflow);return scope;
        }catch(HostAuthorityFailure.AuthenticationFactFailure failed){throw new Conflict("UNAUTHENTICATED",null,null);}
        catch(HostAuthorityFailure.TransactionIntegrityFailure failed){throw new Conflict("STORAGE_UNAVAILABLE",null,null);}
    }
    private Receipt preparedReceipt(UUID project,UUID workflow,UUID actor,WorkflowCommandInput.Prepare command){
        var old=jdbc.query("select receipt,payload_digest,command_type from wf_command_inbox where actor_id=? and project_id=? and workflow_id=? and command_id=?",(r,n)->new String[]{r.getString(1),r.getString(2),r.getString(3)},actor,project,workflow,command.commandId());
        if(old.isEmpty())return null;Receipt result=JSON.readValue(old.getFirst()[0],Receipt.class);
        if(!old.getFirst()[1].equals(command.digest())||!"PREPARE_AND_ACTIVATE_WORKFLOW".equals(old.getFirst()[2]))throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(result.entityRevision()),result.receiptUrl());return result;
    }

    /**
     * Creates a non-runnable DRAFT using only the authenticated administrator and database Host identity.
     * The frozen request does not carry acceptance evidence or a qualified binding; neither is invented.
     */
    public Receipt create(UUID projectId,UUID workflowId,HostPrincipal principal,
                          WorkflowCommandInput.Create command,HostPolicy policy) {
        return create(projectId,workflowId,principal,command,policy,null);
    }

    public Receipt create(UUID projectId,UUID workflowId,HostPrincipal principal,
                          WorkflowCommandInput.Create command,HostPolicy policy,
                          AuthenticatedServerSessionRef authoritySession) {
        // Existing Java callers retain their source signature; qualified is not consumed by CREATE.
        Objects.requireNonNull(policy);
        return create(projectId,workflowId,principal,command,new RegistrationPolicy(policy.featureEnabled()),authoritySession);
    }

    public Receipt create(UUID projectId,UUID workflowId,HostPrincipal principal,
                          WorkflowCommandInput.Create command,RegistrationPolicy policy,
                          AuthenticatedServerSessionRef authoritySession) {
        Objects.requireNonNull(projectId); Objects.requireNonNull(workflowId); Objects.requireNonNull(principal); UUID actor=principal.actorId();
        Objects.requireNonNull(command); Objects.requireNonNull(policy);
        return transactions.execute(status -> {
            lifecycle(projectId);
            verifyAuthority(principal,authoritySession);
            requireAdministrator(principal);
            // Gate SHARE before any workflow/command/queue lock; retain it for installation/create writes.
            WorkflowFormatGateRepository.WriterLease lease=lockGate();
            commandLock(projectId,workflowId,actor,command.commandId());
            if (!projectId.equals(command.projectId())) throw new Conflict("NOT_FOUND",null,null);
            var projects=jdbc.query("select project_id from project where project_id=? for share",
                (rs,n)->rs.getObject(1,UUID.class),projectId);
            if (projects.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            var old=jdbc.query("select receipt,payload_digest from wf_command_inbox where actor_id=? and project_id=? and workflow_id=? and command_id=?",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,projectId,workflowId,command.commandId());
            if (!old.isEmpty()) {
                Receipt receipt=JSON.readValue(old.getFirst()[0],Receipt.class);
                if (!old.getFirst()[1].equals(command.digest()))
                    throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(receipt.entityRevision()),receipt.receiptUrl());
                return receipt;
            }
            if (command.expectedEntityRevision()!=0) throw new Conflict("VERSION_CONFLICT",0L,null);
            if (!policy.featureEnabled()) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
            // workflow_id is the global primary key: include neither project nor command in this lock identity.
            // Order: lifecycle -> authentication -> command -> create target -> sorted roots -> predecessor.
            jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","workflow-create-target:"+workflowId);
            // Serialize root identity checks across distinct workflows before consulting root rows.
            List.of("goal:"+command.goalId(),"grant:"+command.grantId(),"budget:"+command.budgetId()).stream()
                .sorted().forEach(key -> jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","workflow-root:"+key));
            if (Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_workflow where workflow_id=?)",Boolean.class,workflowId)))
                throw new Conflict("STATE_CONFLICT",null,null);
            boolean goalExists=exists("wf_goal_lineage","goal_id",command.goalId());
            boolean grantExists=exists("wf_authorization_grant","grant_id",command.grantId());
            boolean budgetExists=exists("wf_budget_scope","budget_scope_id",command.budgetId());
            String acceptanceRef; UUID predecessor=null;
            if (!goalExists && !grantExists && !budgetExists) {
                acceptanceRef="pending:goal-acceptance:"+command.goalId();
                jdbc.update("insert into wf_goal_lineage(goal_id,project_id,title,acceptance_reference) values (?,?,?,?)",
                    command.goalId(),projectId,command.title(),acceptanceRef);
                jdbc.update("insert into wf_authorization_grant(grant_id,project_id,goal_id,approved_by,approved_scope) values (?,?,?,?,?)",
                    command.grantId(),projectId,command.goalId(),actor.toString(),command.approvedScope());
                jdbc.update("""
                    insert into wf_budget_scope(budget_scope_id,project_id,goal_id,grant_id,max_calls,max_attempts,max_tasks,
                        max_wall_seconds,max_artifact_bytes,max_context_tokens,max_cost,currency)
                    values (?,?,?,?,?,?,?,?,?,?,?,?)""",command.budgetId(),projectId,command.goalId(),command.grantId(),
                    command.maxCalls(),command.maxAttempts(),command.maxTasks(),command.maxWallSeconds(),command.maxArtifactBytes(),
                    command.maxContextTokens(),command.maxCost(),command.currency());
            } else {
                if (!(goalExists && grantExists && budgetExists)) throw new Conflict("STATE_CONFLICT",null,null);
                var roots=jdbc.query("""
                    select l.acceptance_reference from wf_goal_lineage l
                    join wf_authorization_grant g on g.goal_id=l.goal_id and g.project_id=l.project_id
                    join wf_budget_scope b on b.goal_id=l.goal_id and b.project_id=l.project_id and b.grant_id=g.grant_id
                    where l.goal_id=? and l.project_id=? and g.grant_id=? and g.state='ACTIVE'
                      and g.approved_by=? and g.approved_scope=? and b.budget_scope_id=?
                      and b.max_calls=? and b.max_attempts=? and b.max_tasks=? and b.max_wall_seconds=?
                      and b.max_artifact_bytes=? and b.max_context_tokens is not distinct from ?
                      and b.max_cost is not distinct from ? and b.currency is not distinct from ?
                    for share of l,g,b
                    """,(rs,n)->rs.getString(1),command.goalId(),projectId,command.grantId(),actor.toString(),command.approvedScope(),
                    command.budgetId(),command.maxCalls(),command.maxAttempts(),command.maxTasks(),command.maxWallSeconds(),
                    command.maxArtifactBytes(),command.maxContextTokens(),command.maxCost(),command.currency());
                if (roots.isEmpty()) throw new Conflict("STATE_CONFLICT",null,null);
                acceptanceRef=roots.getFirst();
                // Reusing a ledger creates a related successor; never restart an independent root.
                var tips=jdbc.query("""
                    select w.workflow_id from wf_workflow w where w.project_id=? and w.budget_scope_id=? and w.deleted_at is null
                      and not exists(select 1 from wf_workflow next where next.predecessor_id=w.workflow_id)
                    for update of w
                    """,(rs,n)->rs.getObject(1,UUID.class),projectId,command.budgetId());
                if (tips.size()!=1) throw new Conflict("STATE_CONFLICT",null,null);
                predecessor=tips.getFirst();
            }
            UUID host;
            if (lease!=null) {
                try {
                    host=gates.lockInstallationForCreate(lease);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",null,null);
                }
            } else {
                // Gate-less legacy fixture only.
                host=jdbc.queryForObject("select host_id from wf_host_installation where singleton=true for share",UUID.class);
            }
            if (host==null) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
            jdbc.update("""
                insert into wf_workflow(workflow_id,project_id,host_id,goal_id,grant_id,budget_scope_id,predecessor_id,
                    lifecycle,outcome,phase,recovery,dispatch_paused,entity_revision,workflow_seq,title)
                values (?,?,?,?,?,?,?,'DRAFT',null,'PREPARATION','NONE',false,0,1,?)
                """,workflowId,projectId,host,command.goalId(),command.grantId(),command.budgetId(),predecessor,command.title());
            UUID eventId=UUID.randomUUID(),effectId=UUID.randomUUID();
            Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            String event=createdEvent(host,projectId,workflowId,command.goalId(),command.grantId(),command.budgetId(),
                predecessor,actor,command.commandId(),eventId,now,acceptanceRef);
            Receipt receipt=createReceipt(host,projectId,workflowId,command,now);
            String receiptJson=JSON.writeValueAsString(receipt);
            if (lease!=null) {
                try {
                    gates.writeCreateRegistration(lease,new WorkflowFormatGateRepository.EventInput(
                        workflowId,1,eventId,command.commandId(),now,event),effectId,actor,command,receiptJson);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",null,null);
                }
            } else {
                // Gate-less legacy fixture only.
                jdbc.update("insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values (?,1,?,?,cast(? as jsonb),?)",
                    workflowId,eventId,command.commandId(),event,java.sql.Timestamp.from(now));
                jdbc.update("insert into wf_outbox(effect_id,workflow_id,event_id,effect_kind,created_at) values (?,?,?,'WORKFLOW_INITIALIZED',?)",
                    effectId,workflowId,eventId,java.sql.Timestamp.from(now));
                jdbc.update("""
                    insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,payload_digest,receipt,persisted_at)
                    values (?,?,?,?,'CREATE_WORKFLOW',?,?,cast(? as jsonb),?)""",actor,projectId,workflowId,command.commandId(),
                    command.canonicalCommand(),command.digest(),receiptJson,java.sql.Timestamp.from(now));
            }
            wakeAfterCommit();
            return receipt;
        });
    }

    /** Durable owner control intent; a receipt is not proof of pause, stop, cancellation or resume. */
    public Receipt control(UUID projectId,UUID workflowId,HostPrincipal principal,
                           WorkflowCommandInput.Control command,HostPolicy policy) {
        return control(projectId,workflowId,principal,command,policy,null);
    }

    public Receipt control(UUID projectId,UUID workflowId,HostPrincipal principal,
                           WorkflowCommandInput.Control command,HostPolicy policy,
                           AuthenticatedServerSessionRef authoritySession) {
        Objects.requireNonNull(projectId); Objects.requireNonNull(workflowId); Objects.requireNonNull(principal); UUID actor=principal.actorId();
        Objects.requireNonNull(command); Objects.requireNonNull(policy);
        return transactions.execute(status -> {
            lifecycle(projectId);
            verifyAuthority(principal,authoritySession);
            requireAdministrator(principal);
            lockGate();
            commandLock(projectId,workflowId,actor,command.commandId());
            var scope=jdbc.query("select workflow_id from wf_workflow where workflow_id=? and project_id=?",
                (rs,n)->rs.getObject(1,UUID.class),workflowId,projectId);
            if (scope.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            var old=jdbc.query("select receipt,payload_digest from wf_command_inbox where actor_id=? and project_id=? and workflow_id=? and command_id=?",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,projectId,workflowId,command.commandId());
            if (!old.isEmpty()) {
                Receipt receipt=JSON.readValue(old.getFirst()[0],Receipt.class);
                if (!old.getFirst()[1].equals(command.digest()))
                    throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(receipt.entityRevision()),receipt.receiptUrl());
                return receipt;
            }
            var rows=jdbc.query("""
                select host_id,lifecycle,dispatch_paused,recovery,entity_revision,grant_id,workflow_seq
                from wf_workflow where workflow_id=? and project_id=? and deleted_at is null for update
                """,(rs,n)->new ControlRow(rs.getObject(1,UUID.class),rs.getString(2),rs.getBoolean(3),rs.getString(4),
                    rs.getLong(5),rs.getObject(6,UUID.class),rs.getLong(7)),workflowId,projectId);
            if (rows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            ControlRow w=rows.getFirst();
            if (w.revision()!=command.expectedEntityRevision()) throw new Conflict("VERSION_CONFLICT",w.revision(),null);
            if ("ENDED".equals(w.life()) || "CANCELLING".equals(w.life())) throw new Conflict("STATE_CONFLICT",w.revision(),null);
            switch (command.type()) {
                case "PAUSE_DISPATCH" -> {
                    if (!"ACTIVE".equals(w.life()) || w.paused()) throw new Conflict("STATE_CONFLICT",w.revision(),null);
                }
                case "RESUME_DISPATCH" -> {
                    if (!"ACTIVE".equals(w.life()) || !w.paused() || !"NONE".equals(w.recovery()))
                        throw new Conflict("STATE_CONFLICT",w.revision(),null);
                    var grants=jdbc.query("select state from wf_authorization_grant where grant_id=? for share",(rs,n)->rs.getString(1),w.grant());
                    if (grants.isEmpty() || !"ACTIVE".equals(grants.getFirst())) throw new Conflict("STATE_CONFLICT",w.revision(),null);
                    if (!policy.featureEnabled() || !policy.qualified()) throw new Conflict("CAPABILITY_UNVERIFIED",w.revision(),null);
                }
                case "CANCEL_WORKFLOW" -> { /* owner can request safety work even when feature or grant is disabled */ }
                default -> throw new Conflict("INVALID_REQUEST",null,null);
            }
            Instant now=Instant.now(); UUID event=UUID.randomUUID(),effect=UUID.randomUUID();
            Long controlSeq=jdbc.queryForObject("update wf_workflow set control_seq=control_seq+1 where workflow_id=? returning control_seq",Long.class,workflowId);
            if (controlSeq==null) throw new IllegalStateException("control sequence allocation failed");
            String url="/api/projects/"+projectId+"/workflows/"+workflowId+"/commands/"+command.commandId();
            Receipt receipt=new Receipt(1,w.host(),projectId,workflowId,command.commandId(),command.type(),command.digest(),
                "PERSISTED",now.toString(),Long.toString(w.revision()),Long.toString(w.sequence()),null,null,url);
            jdbc.update("""
                insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,payload_digest,receipt,persisted_at)
                values (?,?,?,?,?,?,?,cast(? as jsonb),?)""",actor,projectId,workflowId,command.commandId(),command.type(),
                command.canonicalCommand(),command.digest(),JSON.writeValueAsString(receipt),java.sql.Timestamp.from(now));
            jdbc.update("""
                insert into wf_control_event(event_id,workflow_id,project_id,actor_id,command_id,command_type,control_seq,reason,created_at)
                values (?,?,?,?,?,?,?,?,?)""",event,workflowId,projectId,actor,command.commandId(),command.type(),controlSeq,command.reason(),java.sql.Timestamp.from(now));
            jdbc.update("insert into wf_control_outbox(effect_id,event_id,workflow_id,created_at) values (?,?,?,?)",
                effect,event,workflowId,java.sql.Timestamp.from(now));
            wakeAfterCommit();
            return receipt;
        });
    }

    /** Pending control is observable without acquiring a model slot; no execution is inferred. */
    public List<PendingControl> pendingControls(UUID projectId,UUID workflowId,int limit) {
        if (limit<1 || limit>500) throw new IllegalArgumentException("invalid scan limit");
        return jdbc.query("""
            select e.project_id,o.effect_id,o.workflow_id,e.event_id,e.command_id,e.command_type,e.reason
            from wf_control_outbox o join wf_control_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
            join wf_workflow w on w.workflow_id=o.workflow_id
            where w.project_id=? and o.workflow_id=? and o.state='PENDING' order by e.control_seq limit ?
            """,(rs,n)->new PendingControl(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7)),projectId,workflowId,limit);
    }

    /** Host recovery scan; consumers must recheck current state and prioritize pending cancellation. */
    public List<PendingControl> pendingControls(int limit) {
        if (limit<1 || limit>500) throw new IllegalArgumentException("invalid scan limit");
        return jdbc.query("""
            select e.project_id,o.effect_id,o.workflow_id,e.event_id,e.command_id,e.command_type,e.reason
            from wf_control_outbox o join wf_control_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
            where o.state='PENDING' order by o.created_at,o.effect_id limit ?
            """,(rs,n)->new PendingControl(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7)),limit);
    }

    /**
     * Atomic DB-only handoff to a future control processor. The callback must persist its own
     * durable handoff under this transaction and must not perform I/O or claim an effect executed.
     * CONSUMED means only that handoff committed, never that a writer stopped or control applied.
     */
    public boolean handoffControl(UUID projectId,UUID workflowId,UUID effectId,String consumerId,Consumer<PendingControl> durableHandoff) {
        if (consumerId==null || !consumerId.matches("[A-Za-z0-9_.-]{1,80}")) throw new IllegalArgumentException("invalid consumer id");
        Objects.requireNonNull(durableHandoff);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            lifecycle(projectId);
            lockGate();
            var workflows=jdbc.query("select workflow_id from wf_workflow where workflow_id=? and project_id=? for update",
                (rs,n)->rs.getObject(1,UUID.class),workflowId,projectId);
            if (workflows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            var rows=jdbc.query("""
                select o.effect_id,e.event_id,e.command_id,e.command_type,e.reason,o.state from wf_control_outbox o
                join wf_control_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
                where o.effect_id=? and o.workflow_id=? for update of o
                """,(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                    rs.getString(4),rs.getString(5),rs.getString(6)},effectId,workflowId);
            if (rows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            Object[] row=rows.getFirst();
            if (!"PENDING".equals(row[5])) return false;
            if (jdbc.update("insert into wf_control_consumer_inbox(consumer_id,effect_id) values (?,?) on conflict do nothing",consumerId,effectId)!=1) return false;
            durableHandoff.accept(new PendingControl(projectId,(UUID)row[0],workflowId,(UUID)row[1],(UUID)row[2],(String)row[3],(String)row[4]));
            if (jdbc.update("update wf_control_outbox set state='CONSUMED' where effect_id=? and state='PENDING'",effectId)!=1)
                throw new IllegalStateException("control outbox state conflict");
            return true;
        }));
    }
    /** actor/project-owner and policy must come exclusively from Host authentication and qualification. */
    public Receipt submit(UUID projectId,UUID workflowId,HostPrincipal principal,boolean projectOwner,
                          WorkflowCommandInput.Post command,HostPolicy policy) {
        return submit(projectId,workflowId,principal,projectOwner,command,policy,null);
    }

    public record PostPolicy(HostPolicy host,WorkflowQualificationProof proof){public PostPolicy{Objects.requireNonNull(host);}}
    public Receipt submit(UUID projectId,UUID workflowId,HostPrincipal principal,boolean projectOwner,
                          WorkflowCommandInput.Post command,HostPolicy policy,
                          AuthenticatedServerSessionRef authoritySession) {
        return submitLazy(projectId,workflowId,principal,projectOwner,command,()->new PostPolicy(policy,null),authoritySession);
    }
    /** First current A03/scope/key/CAS transaction ends before any qualification/file IO. */
    public Receipt submitLazy(UUID projectId,UUID workflowId,HostPrincipal principal,boolean projectOwner,
                          WorkflowCommandInput.Post command,java.util.function.Supplier<PostPolicy> outsidePolicy,
                          AuthenticatedServerSessionRef authoritySession) {
        Objects.requireNonNull(outsidePolicy);
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("POST_OWNS_TRANSACTIONS");
        Receipt replay=transactions.execute(status->{
            lifecycle(projectId);verifyAuthority(principal,authoritySession);requireAdministrator(principal);lockGate();
            commandLock(projectId,workflowId,principal.actorId(),command.commandId());
            if(!projectOwner||!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_workflow where workflow_id=? and project_id=?)",Boolean.class,workflowId,projectId)))throw new Conflict("NOT_FOUND",null,null);
            var rows=jdbc.query("select receipt,payload_digest from wf_command_inbox where actor_id=? and project_id=? and workflow_id=? and command_id=?",
                (r,n)->new String[]{r.getString(1),r.getString(2)},principal.actorId(),projectId,workflowId,command.commandId());
            if(!rows.isEmpty()){Receipt old=JSON.readValue(rows.getFirst()[0],Receipt.class);if(!rows.getFirst()[1].equals(command.digest()))throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(old.entityRevision()),old.receiptUrl());return old;}
            long revision=lockActiveRevision(projectId,workflowId);
            if(revision!=command.expectedEntityRevision())throw new Conflict("VERSION_CONFLICT",revision,null);
            return null;
        });
        if(replay!=null)return replay;
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("POST_POLICY_OUTSIDE_TRANSACTION");
        PostPolicy policy=Objects.requireNonNull(outsidePolicy.get());
        return submitFinal(projectId,workflowId,principal,projectOwner,command,policy,authoritySession);
    }
    private Receipt submitFinal(UUID projectId,UUID workflowId,HostPrincipal principal,boolean projectOwner,
                          WorkflowCommandInput.Post command,PostPolicy postPolicy,
                          AuthenticatedServerSessionRef authoritySession) {
        HostPolicy policy=postPolicy.host();
        Objects.requireNonNull(projectId); Objects.requireNonNull(workflowId); Objects.requireNonNull(principal); UUID actor=principal.actorId();
        Objects.requireNonNull(command); Objects.requireNonNull(policy);
        Receipt result=transactions.execute(status -> {
            lifecycle(projectId);
            verifyAuthority(principal,authoritySession);
            requireAdministrator(principal);
            WorkflowFormatGateRepository.WriterLease lease=lockGate();
            // This key lock comes before workflow/task/attempt/mailbox locks and serializes all replays.
            commandLock(projectId,workflowId,actor,command.commandId());
            var scope=jdbc.query("select workflow_id from wf_workflow where workflow_id=? and project_id=?",
                (rs,n)->rs.getObject(1,UUID.class),workflowId,projectId);
            if (scope.isEmpty() || !projectOwner) throw new Conflict("NOT_FOUND",null,null);
            var old=jdbc.query("""
                select receipt,payload_digest from wf_command_inbox where actor_id=? and project_id=? and workflow_id=? and command_id=?
                """,(rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,projectId,workflowId,command.commandId());
            if (!old.isEmpty()) {
                Receipt receipt=JSON.readValue(old.getFirst()[0],Receipt.class);
                if (!old.getFirst()[1].equals(command.digest()))
                    throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(receipt.entityRevision()),receipt.receiptUrl());
                return receipt;
            }
            var workflows=jdbc.query("select host_id,project_id,lifecycle,dispatch_paused,recovery,entity_revision,grant_id from wf_workflow where workflow_id=? and project_id=? and deleted_at is null for update",
                (rs,n)->new WorkflowRow(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getBoolean(4),rs.getString(5),rs.getLong(6),rs.getObject(7,UUID.class)),workflowId,projectId);
            if (workflows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            WorkflowRow workflow=workflows.getFirst();
            // Expected scope comes from the same locked workflow row, never from the request or event.
            ExpectedWorkflowScope expectedScope=new ExpectedWorkflowScope(workflow.host(),workflow.project(),workflowId);
            if (workflow.revision()!=command.expectedEntityRevision()) throw new Conflict("VERSION_CONFLICT",workflow.revision(),null);
            var grants=jdbc.query("select state from wf_authorization_grant where grant_id=? for share",(rs,n)->rs.getString(1),workflow.grant());
            if (grants.isEmpty() || !"ACTIVE".equals(grants.getFirst()) || !"ACTIVE".equals(workflow.life())
                || !"NONE".equals(workflow.recovery())) throw new Conflict("STATE_CONFLICT",workflow.revision(),null);
            if (!policy.featureEnabled() || !policy.qualified()) throw new Conflict("CAPABILITY_UNVERIFIED",workflow.revision(),null);
            var tasks=jdbc.query("select lifecycle,contract_revision,current_attempt_id,assigned_role from wf_task where task_id=? and workflow_id=? for update",
                (rs,n)->new TaskRow(rs.getString(1),rs.getLong(2),rs.getObject(3,UUID.class),rs.getString(4)),command.taskId(),workflowId);
            if (tasks.isEmpty()) throw new Conflict("NOT_FOUND",workflow.revision(),null);
            TaskRow task=tasks.getFirst();
            if (task.contractRevision()!=command.expectedContractRevision()) throw new Conflict("STALE_CONTRACT",workflow.revision(),null);
            if (!command.attemptId().equals(task.currentAttempt()) || !List.of("READY","ACTIVE").contains(task.life()))
                throw new Conflict("STATE_CONFLICT",workflow.revision(),null);
            // Locate immutable binding without locking the attempt, then lock binding before attempt.
            var attempts=jdbc.query("select lifecycle,binding_id,binding_generation from wf_attempt where attempt_id=? and task_id=? and workflow_id=?",
                (rs,n)->new AttemptRow(rs.getString(1),rs.getObject(2,UUID.class),rs.getLong(3)),command.attemptId(),command.taskId(),workflowId);
            if (attempts.isEmpty()) throw new Conflict("NOT_FOUND",workflow.revision(),null);
            AttemptRow attempt=attempts.getFirst();
            if (List.of("STOPPING","ENDED").contains(attempt.life())) throw new Conflict("STATE_CONFLICT",workflow.revision(),null);
            var bindings=jdbc.query("""
                select b.generation,b.active,b.role,
                       p.profile_id,p.workflow_id,p.representation,p.harness,p.harness_version,p.model,p.acceptance_mode,
                       p.sanitized_facts::text as sanitized_facts_json,p.profile_bytes,p.profile_bytes_sha256
                from wf_binding b join wf_profile_snapshot p on p.profile_id=b.profile_id
                where b.binding_id=? and b.workflow_id=? for share of b
                """,(rs,n)->{
                    RawProfileStorageRow raw=new RawProfileStorageRow(rs.getObject("profile_id",UUID.class),
                        rs.getObject("workflow_id",UUID.class),rs.getString("representation"),rs.getString("harness"),
                        rs.getString("harness_version"),rs.getString("model"),rs.getString("acceptance_mode"),
                        rs.getString("sanitized_facts_json"),rs.getBytes("profile_bytes"),rs.getString("profile_bytes_sha256"));
                    ProfileDecodeResult decoded=DECODER.decodeProfile(raw,expectedScope);
                    if (!(decoded instanceof ProfileDecodeResult.Valid valid))
                        throw new Conflict("STORAGE_UNAVAILABLE",workflow.revision(),null);
                    return new BindingRow(rs.getLong("generation"),rs.getBoolean("active"),rs.getString("role"),
                        valid.value().value().acceptanceMode());
                },attempt.binding(),workflowId);
            if (bindings.isEmpty() || !bindings.getFirst().active()
                || bindings.getFirst().generation()!=command.expectedBindingGeneration()
                || attempt.bindingGeneration()!=command.expectedBindingGeneration()
                || !bindings.getFirst().role().equals(task.assignedRole()))
                throw new Conflict("STALE_BINDING",workflow.revision(),null);
            BindingRow binding=bindings.getFirst();
            var lockedAttempts=jdbc.query("select lifecycle,binding_id,binding_generation from wf_attempt where attempt_id=? and task_id=? and workflow_id=? for update",
                (rs,n)->new AttemptRow(rs.getString(1),rs.getObject(2,UUID.class),rs.getLong(3)),command.attemptId(),command.taskId(),workflowId);
            if (lockedAttempts.isEmpty() || !lockedAttempts.getFirst().binding().equals(attempt.binding())
                || lockedAttempts.getFirst().bindingGeneration()!=attempt.bindingGeneration())
                throw new Conflict("STALE_BINDING",workflow.revision(),null);
            attempt=lockedAttempts.getFirst();
            if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_execution_context where attempt_id=? and workflow_id=?)",Boolean.class,command.attemptId(),workflowId))){
                var context=jdbc.queryForMap("select profile_id,profile_key from wf_execution_context where attempt_id=? and workflow_id=?",command.attemptId(),workflowId);
                if(postPolicy.proof()==null||!java.util.Arrays.equals((byte[])context.get("profile_key"),postPolicy.proof().key().bytes()))throw new Conflict("CAPABILITY_UNVERIFIED",workflow.revision(),null);
                postPolicy.proof().requireLocked(workflowId,(UUID)context.get("profile_id"));
                if("STEER_REQUIRED".equals(command.requestedMode()))throw new Conflict("CAPABILITY_UNVERIFIED",workflow.revision(),null);
                if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_attempt where attempt_id=? and current_turn_id is not null) or exists(select 1 from wf_logical_message l join wf_queue_slot q using(logical_message_id) where l.attempt_id=? and q.queue_state in ('QUEUED','CLAIMED'))",Boolean.class,command.attemptId(),command.attemptId())))throw new Conflict("STATE_CONFLICT",workflow.revision(),null);
            }
            if (List.of("STOPPING","ENDED").contains(attempt.life())) throw new Conflict("STATE_CONFLICT",workflow.revision(),null);
            long incomingBytes=command.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if(!capacity.admit(jdbc,workflow.host(),workflowId,attempt.binding(),incomingBytes))return null;
            jdbc.update("insert into wf_mailbox(workflow_id,binding_id) values (?,?) on conflict do nothing",workflowId,attempt.binding());
            Long mailboxSeq=jdbc.queryForObject("update wf_mailbox set next_seq=next_seq+1 where workflow_id=? and binding_id=? returning next_seq-1",
                Long.class,workflowId,attempt.binding());
            if (mailboxSeq==null) throw new IllegalStateException("mailbox allocation failed");
            UUID logical=UUID.randomUUID(),message=UUID.randomUUID(),slot=UUID.randomUUID(),event=UUID.randomUUID(),effect=UUID.randomUUID();
            Instant now=Instant.now();
            jdbc.update("""
                insert into wf_logical_message(logical_message_id,workflow_id,task_id,attempt_id,sender_actor_id,binding_id,binding_generation,contract_revision,created_at)
                values (?,?,?,?,?,?,?,?,?)""",logical,workflowId,command.taskId(),command.attemptId(),actor,attempt.binding(),
                command.expectedBindingGeneration(),command.expectedContractRevision(),java.sql.Timestamp.from(now));
            jdbc.update("""
                insert into wf_message_version(message_id,logical_message_id,message_revision,body,body_digest,created_at)
                values (?,?,0,?,?,?)""",message,logical,command.text(),WorkflowJcs.digestText(command.text()),java.sql.Timestamp.from(now));
            jdbc.update("""
                insert into wf_queue_slot(queue_item_id,workflow_id,binding_id,logical_message_id,message_id,mailbox_seq,requested_mode,acceptance_mode)
                values (?,?,?,?,?,?,?,?)""",slot,workflowId,attempt.binding(),logical,message,mailboxSeq,command.requestedMode(),binding.mode());
            Long seq=jdbc.queryForObject("update wf_workflow set workflow_seq=workflow_seq+1 where workflow_id=? returning workflow_seq",Long.class,workflowId);
            if (seq==null) throw new IllegalStateException("workflow sequence allocation failed");
            String eventJson=event(workflow.host(),workflowId,command.commandId(),event,seq,now,logical,message,slot,mailboxSeq,
                command.requestedMode(),binding.mode(),"QUEUED",0);
            if (lease==null) {
                jdbc.update("insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values (?,?,?,?,cast(? as jsonb),?)",
                    workflowId,seq,event,command.commandId(),eventJson,java.sql.Timestamp.from(now));
                jdbc.update("insert into wf_outbox(effect_id,workflow_id,event_id,effect_kind,created_at) values (?,?,?,'ELIGIBILITY',?)",
                    effect,workflowId,event,java.sql.Timestamp.from(now));
            } else {
                // Single event/outbox write under the gate. The sequence was allocated once above; do
                // not also insert the legacy rows here. Gate scope/lease rejection is a runtime storage
                // failure at this boundary, not a 500 and not a client error.
                try {
                    gates.insertEligibility(lease,new WorkflowFormatGateRepository.EventInput(workflowId,seq,event,
                        command.commandId(),now,eventJson),effect);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",workflow.revision(),null);
                }
            }
            String url="/api/projects/"+projectId+"/workflows/"+workflowId+"/commands/"+command.commandId();
            Receipt receipt=new Receipt(1,workflow.host(),projectId,workflowId,command.commandId(),"POST_MESSAGE",command.digest(),
                "PERSISTED",now.toString(),Long.toString(workflow.revision()),Long.toString(seq),message,slot,url);
            jdbc.update("""
                insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,payload_digest,receipt,persisted_at)
                values (?,?,?,?,'POST_MESSAGE',?,?,cast(? as jsonb),?)""",actor,projectId,workflowId,command.commandId(),
                command.canonicalCommand(),command.digest(),JSON.writeValueAsString(receipt),java.sql.Timestamp.from(now));
            wakeAfterCommit();
            return receipt;
        });
        // A refusal commits only the updated watermarks. Throwing inside the transaction would lose hysteresis.
        if(result==null)throw new Conflict("QUEUE_FULL",command.expectedEntityRevision(),null);
        return result;
    }
    /** Candidate publication may read external files between two authenticated transactions. */
    public Receipt quality(UUID project,UUID workflow,HostPrincipal principal,AuthenticatedServerSessionRef session,
                           WorkflowQualityCommands.QaActor qa,WorkflowCommandInput.Quality command,
                           boolean enabled,WorkflowQualityCommands quality) {
        boolean qaCommand=List.of("ACCEPT_TASK","REPORT_REVIEW").contains(command.type());
        if (qaCommand!=(qa!=null)) throw new Conflict("FORBIDDEN",null,null);
        if (quality==null) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
        boolean needsFiles=List.of("REPORT_RESULT","RETURN_CONTROL").contains(command.type());
        if (!needsFiles) return qualityTransaction(project,workflow,principal,session,qa,command,enabled,quality,null,false);
        Receipt replay=qualityTransaction(project,workflow,principal,session,qa,command,enabled,quality,null,true);
        if (replay!=null) return replay;
        WorkflowCandidateStore.Prepared prepared;
        try {
            prepared=quality.prepare(project,workflow,command);
        } catch (Conflict failure) {
            Receipt concurrent=qualityTransaction(project,workflow,principal,session,qa,command,enabled,quality,null,true);
            if (concurrent!=null) return concurrent;
            throw failure;
        }
        return qualityTransaction(project,workflow,principal,session,qa,command,enabled,quality,prepared,false);
    }

    public Receipt requestRework(UUID project,UUID workflow,HostPrincipal principal,AuthenticatedServerSessionRef session,
            WorkflowCommandInput.Quality command,boolean enabled,WorkflowQualityCommands quality,PrepareConsumer consumer,
            java.util.function.Function<UUID,HostPolicy> policyForProfile) {
        if (!"REQUEST_REWORK".equals(command.type()) || quality==null || consumer==null)
            throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
        Receipt replay=qualityTransaction(project,workflow,principal,session,null,command,enabled,quality,null,true);
        if(replay!=null)return replay;
        WorkflowManagedRepair.Plan plan;
        try {
            var target=WorkflowManagedRepair.target(jdbc,project,workflow,
                UUID.fromString(command.payload().path("resultId").asString()),Long.parseLong(command.payload().path("candidateRevision").asString()));
            var policy=policyForProfile.apply(target.profile());
            if (!policy.featureEnabled() || !policy.qualified()) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
            var prepare=WorkflowManagedRepair.preparation(target);
            var inputs=consumer.prepareOutside(project,target.workflow(),prepare);
            if(!inputs.workspace().inputDigest().equals(target.input()))throw new Conflict("CANDIDATE_INTEGRITY",null,null);
            plan=new WorkflowManagedRepair.Plan(target,prepare,inputs,consumer);
        }catch(Conflict failure) {
            Receipt concurrent=qualityTransaction(project,workflow,principal,session,null,command,enabled,quality,null,true);
            if(concurrent!=null)return concurrent;
            throw failure;
        }
        return qualityTransaction(project,workflow,principal,session,null,command,enabled,quality,null,false,plan);
    }

    private Receipt qualityTransaction(UUID project,UUID workflow,HostPrincipal principal,
        AuthenticatedServerSessionRef session,WorkflowQualityCommands.QaActor qa,WorkflowCommandInput.Quality command,
        boolean enabled,WorkflowQualityCommands quality,WorkflowCandidateStore.Prepared prepared,boolean preflight) {
        return qualityTransaction(project,workflow,principal,session,qa,command,enabled,quality,prepared,preflight,null);
    }
    private Receipt qualityTransaction(UUID project,UUID workflow,HostPrincipal principal,
        AuthenticatedServerSessionRef session,WorkflowQualityCommands.QaActor qa,WorkflowCommandInput.Quality command,
        boolean enabled,WorkflowQualityCommands quality,WorkflowCandidateStore.Prepared prepared,boolean preflight,WorkflowManagedRepair.Plan repair) {
        return transactions.execute(status -> {
            lifecycle(project);
            UUID actor;
            if (qa==null) {
                verifyAuthority(principal,session);
                requireAdministrator(principal);
                actor=principal.actorId();
            } else {
                if (!project.equals(qa.project()) || !workflow.equals(qa.workflow())) throw new Conflict("NOT_FOUND",null,null);
                quality.lockQaIssuer(qa);
                actor=qa.assignmentId();
            }
            var lease=lockGate();
            if (lease==null) throw new Conflict("STORAGE_UNAVAILABLE",null,null);
            commandLock(project,workflow,actor,command.commandId());
            var workflows=jdbc.queryForList("""
                select w.* from wf_workflow w where w.workflow_id=? and w.project_id=? and w.host_id=? for update
                """,workflow,project,lease.gate().hostId());
            if (workflows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            var row=workflows.getFirst();
            var grants=jdbc.queryForList("select state from wf_authorization_grant where grant_id=? for share",
                String.class,row.get("grant_id"));
            if (qa!=null) quality.requireQaScope(WorkflowQualityCommands.scope(qa),qa);
            var previous=jdbc.query("""
                select receipt,payload_digest from wf_command_inbox
                where actor_id=? and project_id=? and workflow_id=? and command_id=?
                """,(rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,project,workflow,command.commandId());
            if (!previous.isEmpty()) {
                Receipt old=JSON.readValue(previous.getFirst()[0],Receipt.class);
                if (!command.digest().equals(previous.getFirst()[1]))
                    throw new Conflict("COMMAND_KEY_CONFLICT",Long.parseLong(old.entityRevision()),old.receiptUrl());
                return old;
            }
            if (row.get("deleted_at")!=null) throw new Conflict("NOT_FOUND",null,null);
            if (!enabled) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
            long revision=((Number)row.get("entity_revision")).longValue();
            if (revision!=command.expectedEntityRevision()) throw new Conflict("VERSION_CONFLICT",revision,null);
            boolean returning="RETURN_CONTROL".equals(command.type());
            if (!"ACTIVE".equals(row.get("lifecycle")) || (!returning && !"NONE".equals(row.get("recovery"))
                && !"TAKE_OVER".equals(command.type())) || !grants.equals(List.of("ACTIVE")))
                throw new Conflict("STATE_CONFLICT",revision,null);
            boolean cancellationPending=Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from wf_control_outbox o join wf_control_event e using(event_id,workflow_id)
                    where o.workflow_id=? and o.state='PENDING' and e.command_type='CANCEL_WORKFLOW')
                """,Boolean.class,workflow));
            if (cancellationPending) throw new Conflict("STATE_CONFLICT",revision,null);
            if (preflight) {
                quality.preflight(project,workflow,actor,command);
                return null;
            }
            if ("REQUEST_REWORK".equals(command.type()) && repair==null) throw new Conflict("CAPABILITY_UNVERIFIED",null,null);
            if (repair!=null) {
                if(Boolean.TRUE.equals(row.get("dispatch_paused")))throw new Conflict("STATE_CONFLICT",revision,null);
                var actual=WorkflowManagedRepair.target(jdbc,project,workflow,UUID.fromString(command.payload().path("resultId").asString()),
                    Long.parseLong(command.payload().path("candidateRevision").asString()));
                if(!actual.equals(repair.target()))throw new Conflict("STATE_CONFLICT",revision,null);
            }
            UUID defect=quality.apply(project,workflow,actor,principal==null?0:principal.credentialGeneration(),qa,command,prepared,lease);
            UUID successor=null, message=null, queue=null;
            if(repair!=null) {
                successor=repair.target().workflow();
                var childScope=prepareScope(project,successor,principal,session);
                var facts=JSON.createObjectNode().put("predecessorWorkflowId",workflow.toString())
                    .put("defectId",defect.toString()).put("manifestDigest",repair.target().manifest());
                facts.set("review",repair.target().review());
                WorkflowManagedRepair.budget(jdbc,workflow,facts);
                var task=repair.consumer().repair(childScope,successor,repair.command(),repair.inputs(),defect,facts);
                var post=WorkflowManagedRepair.assignment(repair.target(),task);
                var handoff=submitFinal(project,successor,principal,true,post,new PostPolicy(new HostPolicy(true,true),repair.inputs().profile()),session);
                message=handoff.messageId();queue=handoff.queueItemId();
            }
            long sequence=jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow);
            Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            String url="/api/projects/"+project+"/workflows/"+workflow+"/commands/"+command.commandId();
            var receipt=new Receipt(1,lease.gate().hostId(),project,workflow,command.commandId(),command.type(),
                command.digest(),"PERSISTED",now.toString(),Long.toString(revision+1),Long.toString(sequence),message,queue,url,successor);
            jdbc.update("""
                insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,
                    canonical_command,payload_digest,receipt,persisted_at)
                values(?,?,?,?,?,?,?,cast(? as jsonb),?)
                """,actor,project,workflow,command.commandId(),command.type(),command.canonicalCommand(),command.digest(),
                JSON.writeValueAsString(receipt),java.sql.Timestamp.from(now));
            return receipt;
        });
    }

    public Receipt getQualityReceipt(WorkflowQualityCommands.QaActor qa,UUID commandId,WorkflowQualityCommands quality) {
        return transactions.execute(status -> {
            quality.requireQaScope(WorkflowQualityCommands.scope(qa),qa);
            Receipt receipt=get(qa.project(),qa.workflow(),qa.assignmentId(),commandId,true);
            if (!List.of("ACCEPT_TASK","REPORT_REVIEW").contains(receipt.commandType()))
                throw new Conflict("NOT_FOUND",null,null);
            return receipt;
        });
    }

    /** A scoped 404 means only that this actor cannot currently read a receipt. */
    public Receipt get(UUID projectId,UUID workflowId,UUID actor,UUID commandId,boolean projectOwner) {
        if (!projectOwner) throw new Conflict("NOT_FOUND",null,null);
        var rows=jdbc.query("""
            select c.receipt from wf_command_inbox c join wf_workflow w on w.workflow_id=c.workflow_id and w.project_id=c.project_id
            where c.project_id=? and c.workflow_id=? and c.actor_id=? and c.command_id=?
            """,(rs,n)->JSON.readValue(rs.getString(1),Receipt.class),projectId,workflowId,actor,commandId);
        if (rows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
        return rows.getFirst();
    }
    /** Read-only recovery scan. There is no native dispatch consumer until BE-103/104. */
    public List<PendingEffect> pending(int limit) {
        if (limit<1 || limit>500) throw new IllegalArgumentException("invalid scan limit");
        return jdbc.query("select effect_id,workflow_id,event_id,effect_kind from wf_outbox where state='PENDING' order by created_at,effect_id limit ?",
            (rs,n)->new PendingEffect(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),rs.getString(4)),limit);
    }

    /**
     * Internal tombstone for an unclaimed slot. No public edit/withdraw endpoint is introduced.
     * Host supplies actor/owner; repeated same-revision withdrawal returns the original fact.
     */
    public Withdrawal withdraw(UUID projectId,UUID workflowId,UUID queueItemId,UUID actor,boolean projectOwner,long expectedRevision) {
        if (expectedRevision<0 || expectedRevision==Long.MAX_VALUE) throw new Conflict("VERSION_CONFLICT",null,null);
        return transactions.execute(status -> {
            lifecycle(projectId);
            WorkflowFormatGateRepository.WriterLease lease=lockGate();
            var workflows=jdbc.query("select host_id,project_id from wf_workflow where workflow_id=? and project_id=? for update",
                (rs,n)->new WithdrawWorkflow(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)),workflowId,projectId);
            if (workflows.isEmpty() || !projectOwner) throw new Conflict("NOT_FOUND",null,null);
            WithdrawWorkflow workflow=workflows.getFirst();
            ExpectedWorkflowScope scope=new ExpectedWorkflowScope(workflow.host(),workflow.project(),workflowId);
            var queues=jdbc.query("""
                select q.logical_message_id,q.message_id,q.mailbox_seq,q.requested_mode,q.acceptance_mode,
                       q.queue_revision,q.queue_state,l.sender_actor_id
                from wf_queue_slot q join wf_logical_message l on l.logical_message_id=q.logical_message_id
                where q.workflow_id=? and q.queue_item_id=? for update of q
                """,(rs,n)->new QueueRow(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3),
                    rs.getString(4),rs.getString(5),rs.getLong(6),rs.getString(7),rs.getObject(8,UUID.class)),workflowId,queueItemId);
            if (queues.isEmpty() || !actor.equals(queues.getFirst().sender())) throw new Conflict("NOT_FOUND",null,null);
            QueueRow q=queues.getFirst();
            if ("WITHDRAWN".equals(q.state()) && q.revision()==expectedRevision+1) {
                var previous=jdbc.query("select event_id,queue_revision from wf_queue_withdrawal where queue_item_id=? and workflow_id=? and actor_id=?",
                    (rs,n)->new Withdrawal(queueItemId,rs.getObject(1,UUID.class),Long.toString(rs.getLong(2))),queueItemId,workflowId,actor);
                if (!previous.isEmpty()) return previous.getFirst();
            }
            if (q.revision()!=expectedRevision) throw new Conflict("VERSION_CONFLICT",q.revision(),null);
            if (!"QUEUED".equals(q.state())) throw new Conflict("STATE_CONFLICT",q.revision(),null);
            if (lease!=null) {
                // Validate+lock the complete typed target and consume its pending eligibility through the
                // narrow gate function before any slot/event mutation. Direct outbox/inbox writes are not
                // role-safe under V42.
                try {
                    gates.consumePendingForWithdrawal(lease,workflowId,queueItemId,"WITHDRAWN_TOMBSTONE");
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",q.revision(),null);
                }
            }
            int updated=jdbc.update("update wf_queue_slot set queue_state='WITHDRAWN',queue_revision=queue_revision+1 where queue_item_id=? and queue_revision=? and queue_state='QUEUED'",
                queueItemId,expectedRevision);
            if (updated!=1) throw new Conflict("VERSION_CONFLICT",null,null);
            Long seq=jdbc.queryForObject("update wf_workflow set workflow_seq=workflow_seq+1 where workflow_id=? returning workflow_seq",Long.class,workflowId);
            UUID eventId=UUID.randomUUID(); Instant now=Instant.now();
            String body=event(workflow.host(),workflowId,eventId,eventId,Objects.requireNonNull(seq),now,q.logical(),q.message(),queueItemId,q.mailboxSeq(),
                q.requested(),q.acceptance(),"WITHDRAWN",expectedRevision+1);
            if (lease!=null) {
                try {
                    gates.insertWithdrawalEvent(lease,new WorkflowFormatGateRepository.EventInput(
                        workflowId,seq,eventId,eventId,now,body),queueItemId);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",q.revision(),null);
                }
            } else {
                // Legacy gate-less test path only; production consumes through consumePendingForWithdrawal.
                jdbc.update("insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values (?,?,?,?,cast(? as jsonb),?)",
                    workflowId,seq,eventId,eventId,body,java.sql.Timestamp.from(now));
            }
            if (lease==null) {
                var effects=jdbc.query("""
                    select o.effect_id,
                           e.workflow_id,e.workflow_seq,e.event_id,e.causation_id,e.created_at,
                           e.payload_format,e.payload_entity_kind,e.event_json::text as event_json,
                           e.event_bytes,e.event_bytes_sha256
                    from wf_outbox o join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
                    where o.workflow_id=? and o.state='PENDING' and o.effect_kind='ELIGIBILITY'
                      and e.payload_format='JSONB_V1' and e.payload_entity_kind is null
                      and e.event_json #>> '{entity,kind}'='DELIVERY'
                      and (case when e.payload_format='JSONB_V1' and e.payload_entity_kind is null
                                 and e.event_json #>> '{entity,kind}'='DELIVERY'
                                then (e.event_json #>> '{entity,value,queueItemId}')::uuid end)=?
                    order by o.effect_id for update of o
                    """,(rs,n)->new PendingTarget(rs.getObject("effect_id",UUID.class),rawEvent(rs)),workflowId,queueItemId);
                for (PendingTarget pending : effects) {
                    EventDecodeResult decoded=DECODER.decodeEvent(pending.row(),scope);
                    if (!(decoded instanceof EventDecodeResult.Valid valid)
                        || !(valid.value().value().entity() instanceof DecodedSnapshotEntity.Delivery delivery)
                        || !queueItemId.equals(delivery.queueItemId()))
                        throw new Conflict("STORAGE_UNAVAILABLE",q.revision(),null);
                    consumeWithdrawnEffect(pending.effectId());
                }
            }
            jdbc.update("insert into wf_queue_withdrawal(queue_item_id,workflow_id,actor_id,event_id,queue_revision,withdrawn_at) values (?,?,?,?,?,?)",
                queueItemId,workflowId,actor,eventId,expectedRevision+1,java.sql.Timestamp.from(now));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { try { wake.run(); } catch (RuntimeException ignored) { } }
            });
            return new Withdrawal(queueItemId,eventId,Long.toString(expectedRevision+1));
        });
    }

    /**
     * Internal DB-only inbox/outbox handoff. The callback must persist its own durable effect in
     * this transaction, follow workflow-first lock order, and never perform external I/O. Consumed
     * eligibility is not evidence of native claim, SEND_STARTED, delivery or business acceptance.
     */
    public boolean consumeEffect(UUID projectId,UUID workflowId,UUID effectId,String consumerId,Consumer<PendingEffect> mutation) {
        if (consumerId==null || !consumerId.matches("[A-Za-z0-9_.-]{1,80}")) throw new IllegalArgumentException("invalid consumer id");
        Objects.requireNonNull(mutation);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            lifecycle(projectId);
            var lease=lockGate();
            var workflows=jdbc.query("select workflow_id from wf_workflow where workflow_id=? and project_id=? for update",
                (rs,n)->rs.getObject(1,UUID.class),workflowId,projectId);
            if (workflows.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            if (lease!=null) {
                // Classify under the workflow lock without taking an effect lock; the V45 API then
                // locks/decodes the exact row and handles ELIGIBILITY or WORKFLOW_INITIALIZED.
                var classified=jdbc.query("select effect_kind,state from wf_outbox where effect_id=? and workflow_id=?",
                    (rs,n)->new String[]{rs.getString(1),rs.getString(2)},effectId,workflowId);
                if (classified.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
                if (!"PENDING".equals(classified.getFirst()[1])) return false;
                java.util.Optional<WorkflowFormatGateRepository.ConsumedEffect> consumed;
                try {
                    consumed=gates.consumePendingEffectWithIdentity(lease,workflowId,effectId,consumerId);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",null,null);
                }
                if (consumed.isEmpty()) return false;
                var identity=consumed.get();
                PendingEffect pending=new PendingEffect(identity.effectId(),identity.workflowId(),
                    identity.eventId(),identity.effectKind());
                // DB-only callback; any exception rolls back inbox/outbox and business rows together.
                mutation.accept(pending);
                return true;
            }
            var effects=jdbc.query("select effect_id,event_id,effect_kind,state from wf_outbox where effect_id=? and workflow_id=? for update",
                (rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4)},effectId,workflowId);
            if (effects.isEmpty()) throw new Conflict("NOT_FOUND",null,null);
            Object[] row=effects.getFirst();
            if (!"PENDING".equals(row[3])) return false;
            PendingEffect pending=new PendingEffect((UUID)row[0],workflowId,(UUID)row[1],(String)row[2]);
            if (jdbc.update("insert into wf_consumer_inbox(consumer_id,effect_id) values (?,?) on conflict do nothing",consumerId,effectId)!=1) return false;
            mutation.accept(pending);
            if (jdbc.update("update wf_outbox set state='CONSUMED' where effect_id=? and state='PENDING'",effectId)!=1)
                throw new IllegalStateException("outbox state conflict");
            return true;
        }));
    }

    /** Attempt a managed freeze before consuming eligibility. A budget wait commits its projection only. */
    public UUID freezeEligible(UUID projectId, UUID workflowId, UUID effectId,
                               java.util.function.Function<PendingEffect, UUID> freeze) {
        return transactions.execute(status -> {
            lifecycle(projectId);
            var lease = lockGate();
            if (jdbc.queryForList("select workflow_id from wf_workflow where workflow_id=? and project_id=? for update",
                    UUID.class, workflowId, projectId).isEmpty())
                throw new Conflict("NOT_FOUND", null, null);
            var run = new java.util.concurrent.atomic.AtomicReference<UUID>();
            gates.handoffPendingEligibility(lease, workflowId, effectId, "MANAGED_T2", effect -> {
                run.set(freeze.apply(new PendingEffect(effect.effectId(), effect.workflowId(), effect.eventId(), "ELIGIBILITY")));
                return run.get() != null;
            });
            return run.get();
        });
    }
    /**
     * Real A03 authority in the command's own transaction. It runs after lifecycle and before the
     * installation/gate/workflow locks. A null authority is the legacy test/construction path and does
     * not certify production; production wiring always supplies the bean.
     */
    private void verifyAuthority(HostPrincipal principal, AuthenticatedServerSessionRef session) {
        if (authority==null) return;
        if (session==null) throw new Conflict("UNAUTHENTICATED",null,null);
        try {
            CurrentTransactionConnection current = CurrentTransactionConnection.capture(dataSource);
            VerifiedHostAuthority verified = authority.verify(current, session);
            verified.requireActiveIn(current);
            if (!verified.actorId().equals(principal.actorId())
                || verified.currentCredentialGeneration()!=principal.credentialGeneration())
                throw new Conflict("UNAUTHENTICATED",null,null);
            if (gates!=null) {
                try {
                    gates.lockInstallationForWriter(writerContext);
                } catch (IllegalStateException rejected) {
                    throw new Conflict("STORAGE_UNAVAILABLE",null,null);
                }
            } else {
                // Gate-less legacy fixtures only; this direct SHARE is not a production role path.
                var hosts=jdbc.query("select host_id from wf_host_installation where singleton for share",
                    (rs,n)->rs.getObject(1,UUID.class));
                if (hosts.size()!=1) throw new Conflict("STORAGE_UNAVAILABLE",null,null);
            }
        } catch (HostAuthorityFailure.AuthenticationFactFailure failure) {
            throw new Conflict("UNAUTHENTICATED",null,null);
        } catch (HostAuthorityFailure.TransactionIntegrityFailure failure) {
            throw new Conflict("STORAGE_UNAVAILABLE",null,null);
        }
    }

    private void lifecycle(UUID project) {
        jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))","conversation-lifecycle:"+project);
    }

    private long lockActiveRevision(UUID project, UUID workflow) {
        return jdbc.queryForList("""
            select entity_revision from wf_workflow
            where workflow_id=? and project_id=? and deleted_at is null for update
            """, Long.class, workflow, project).stream().findFirst()
            .orElseThrow(() -> new Conflict("NOT_FOUND", null, null));
    }
    /**
     * Gate SHARE in the current transaction, before any workflow/queue lock. The gate row supplies the
     * writer epoch/reader floor; bytesWrite is false because this store still writes legacy JSONB. A
     * rejected gate is an unavailable runtime boundary (503), not a 401/409 fallback.
     */
    private WorkflowFormatGateRepository.WriterLease lockGate() {
        if (gates==null) return null;
        try {
            gates.lockInstallationForWriter(writerContext);
            return gates.lockWriter(writerContext);
        } catch (IllegalStateException rejected) {
            throw new Conflict("STORAGE_UNAVAILABLE",null,null);
        }
    }
    private void consumeWithdrawnEffect(UUID effect) {
        jdbc.update("insert into wf_consumer_inbox(consumer_id,effect_id) values ('WITHDRAWN_TOMBSTONE',?) on conflict do nothing",effect);
        jdbc.update("update wf_outbox set state='CONSUMED' where effect_id=? and state='PENDING'",effect);
    }
    private void requireAdministrator(HostPrincipal principal) {
        var rows=jdbc.query("select actor_id from console_administrator where singleton=true and actor_id=? and enabled and credential_generation=? for share",
            (rs,n)->rs.getObject(1,UUID.class),principal.actorId(),principal.credentialGeneration());
        if (rows.isEmpty()) throw new Conflict("UNAUTHENTICATED",null,null);
        var sessions=jdbc.query("select expiry_time from spring_session where session_id=? for share",
            (rs,n)->rs.getLong(1),principal.sessionId());
        long now=System.currentTimeMillis();
        if (sessions.isEmpty() || sessions.getFirst()<=now || principal.expiresAtEpochMillis()<=now)
            throw new Conflict("UNAUTHENTICATED",null,null);
    }
    private void commandLock(UUID project,UUID workflow,UUID actor,UUID command) {
        String key="workflow-command:"+project+":"+workflow+":"+actor+":"+command;
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))",key);
    }
    private boolean exists(String table,String column,UUID id) {
        // Only these internal fixed identifiers are permitted; no SQL identifier comes from a request.
        if (!List.of("wf_goal_lineage:goal_id","wf_authorization_grant:grant_id","wf_budget_scope:budget_scope_id")
            .contains(table+":"+column)) throw new IllegalArgumentException("invalid root identity");
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from "+table+" where "+column+"=?)",Boolean.class,id));
    }
    private void wakeAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { try { wake.run(); } catch (RuntimeException ignored) { /* durable outbox survives a lost wake */ } }
        });
    }
    static Receipt createReceipt(UUID host, UUID project, UUID workflow, WorkflowCommandInput.Create command, Instant now) {
        String url="/api/projects/"+project+"/workflows/"+workflow+"/commands/"+command.commandId();
        return new Receipt(1,host,project,workflow,command.commandId(),"CREATE_WORKFLOW",command.digest(),
            "PERSISTED",now.toString(),"0","1",null,null,url);
    }

    static String createdEvent(UUID host,UUID project,UUID workflow,UUID goal,UUID grant,UUID budget,UUID predecessor,
                               UUID actor,UUID cause,UUID event,Instant now,String acceptanceRef) {
        ObjectNode value=JSON.createObjectNode();
        value.put("workflowId",workflow.toString()); value.put("projectId",project.toString()); value.put("hostId",host.toString());
        value.put("lifecycle","DRAFT"); value.putNull("outcome"); value.put("phase","PREPARATION");
        value.put("displayStatus","DRAFT"); value.put("entityRevision","0"); value.put("dispatchPaused",false);
        // New workflow has no attempt, run or writer: zero is authoritative for this new identity.
        value.put("activeCount",0); value.put("recoveryState","NONE");
        var blockers=value.putArray("blockers");
        if (acceptanceRef.startsWith("pending:goal-acceptance:")) {
            ObjectNode blocker=blockers.addObject(); blocker.put("kind","GOAL_ACCEPTANCE_UNRESOLVED");
            blocker.putNull("owner"); blocker.put("scope","GOAL"); blocker.put("reference",acceptanceRef);
        }
        var state=new dev.agentsmaster.domain.workflow.WorkflowModel.Workflow(workflow,project,host,goal,grant,budget,predecessor,
            dev.agentsmaster.domain.workflow.WorkflowModel.WorkflowLife.DRAFT,null,
            dev.agentsmaster.domain.workflow.WorkflowModel.Phase.PREPARATION,
            dev.agentsmaster.domain.workflow.WorkflowModel.Recovery.NONE,false,0);
        var authority=new dev.agentsmaster.domain.workflow.WorkflowAuthorization();
        var decisions=authority.allowed(state,new dev.agentsmaster.domain.workflow.WorkflowAuthorization.Principal(actor,project,true),null,null,
            new dev.agentsmaster.domain.workflow.WorkflowAuthorization.Conditions(true,false,false,true));
        var actions=value.putArray("allowedActions");
        for (var action:dev.agentsmaster.domain.workflow.WorkflowAuthorization.Action.values()) {
            var decision=decisions.get(action); boolean implemented=action==dev.agentsmaster.domain.workflow.WorkflowAuthorization.Action.CANCEL_WORKFLOW;
            boolean enabled=decision.enabled() && implemented;
            ObjectNode item=actions.addObject();item.put("action",action.name());item.put("enabled",enabled);
            if (enabled) item.putNull("reasonCode"); else item.put("reasonCode",decision.enabled()?"CAPABILITY_UNVERIFIED":decision.reasonCode());
            item.put("expectedEntityRevision","0");
        }
        ObjectNode entity=JSON.createObjectNode(); entity.put("kind","WORKFLOW"); entity.set("value",value);
        ObjectNode envelope=JSON.createObjectNode(); envelope.put("schemaVersion",1); envelope.put("eventId",event.toString());
        envelope.put("hostId",host.toString()); envelope.put("workflowId",workflow.toString()); envelope.put("workflowSeq","1");
        envelope.put("causationId",cause.toString()); envelope.put("occurredAt",now.toString());
        envelope.put("type","ENTITY_UPSERTED"); envelope.set("entity",entity); return JSON.writeValueAsString(envelope);
    }
    private record WorkflowRow(UUID host,UUID project,String life,boolean paused,String recovery,long revision,UUID grant) { }
    private record ControlRow(UUID host,String life,boolean paused,String recovery,long revision,UUID grant,long sequence) { }
    private record TaskRow(String life,long contractRevision,UUID currentAttempt,String assignedRole) { }
    private record AttemptRow(String life,UUID binding,long bindingGeneration) { }
    private record BindingRow(long generation,boolean active,String role,String mode) { }
    private record WithdrawWorkflow(UUID host,UUID project) { }
    private record PendingTarget(UUID effectId,RawEventStorageRow row) { }
    private static RawEventStorageRow rawEvent(ResultSet rs) throws SQLException {
        return new RawEventStorageRow(rs.getObject("workflow_id",UUID.class),rs.getLong("workflow_seq"),
            rs.getObject("event_id",UUID.class),rs.getObject("causation_id",UUID.class),
            rs.getTimestamp("created_at").toInstant(),rs.getString("payload_format"),
            rs.getString("payload_entity_kind"),rs.getString("event_json"),
            rs.getBytes("event_bytes"),rs.getString("event_bytes_sha256"));
    }
    private record QueueRow(UUID logical,UUID message,long mailboxSeq,String requested,String acceptance,long revision,String state,UUID sender) { }
    private static String event(UUID host,UUID workflow,UUID cause,UUID event,long seq,Instant now,UUID logical,UUID message,
                                UUID queue,long mailboxSeq,String requested,String acceptance,String queueState,long queueRevision) {
        ObjectNode delivery=JSON.createObjectNode();
        delivery.put("queueItemId",queue.toString()); delivery.put("logicalMessageId",logical.toString());
        delivery.put("messageId",message.toString()); delivery.put("messageRevision","0"); delivery.put("queueRevision",Long.toString(queueRevision));
        delivery.put("mailboxSeq",Long.toString(mailboxSeq)); delivery.putNull("dispatchId"); delivery.put("queueState",queueState);
        delivery.put("requestedMode",requested); delivery.putNull("actualPath"); delivery.putNull("targetTurnId");
        delivery.putNull("fallbackReason"); delivery.putNull("nativeEvidence"); delivery.put("businessAcceptance","PENDING");
        delivery.putNull("acceptanceReceipt"); delivery.put("acceptanceMode",acceptance); delivery.putNull("evidenceRef");
        delivery.putNull("observedAt"); delivery.put("dispatchPhase","NOT_CLAIMED"); delivery.putNull("sendStartedAt");
        ObjectNode entity=JSON.createObjectNode(); entity.put("kind","DELIVERY"); entity.set("value",delivery);
        ObjectNode envelope=JSON.createObjectNode(); envelope.put("schemaVersion",1); envelope.put("eventId",event.toString());
        envelope.put("hostId",host.toString()); envelope.put("workflowId",workflow.toString()); envelope.put("workflowSeq",Long.toString(seq));
        envelope.put("causationId",cause.toString()); envelope.put("occurredAt",now.toString()); envelope.put("type","ENTITY_UPSERTED");
        envelope.set("entity",entity); return JSON.writeValueAsString(envelope);
    }
}
