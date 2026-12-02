package dev.agentsmaster.persistence.workflow;

import dev.agentsmaster.persistence.RunJournal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Stable T2 preparation -> independent admission -> T2 confirmation. No provider IO in a state transaction. */
public final class ManagedExecutionRepository {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final WorkflowFormatGateRepository gates;
    private final long initialLeaseMillis;private final WorkflowWriterContext writer;private final WorkflowExecutionProjection projection;private final UUID owner=UUID.randomUUID();
    public ManagedExecutionRepository(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowExecutionProjection projection){this(jdbc,tx,gates,writer,projection,java.time.Duration.ofMinutes(5));}
    /** Server-owned timing seam: only shortens the initial lease; renewal is always five DB-clock minutes. */
    public ManagedExecutionRepository(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowExecutionProjection projection,java.time.Duration initialLease){
        long millis=Objects.requireNonNull(initialLease).toMillis();if(millis<1||millis>300000)throw new IllegalArgumentException("INITIAL_LEASE_RANGE");
        this.initialLeaseMillis=millis;this.jdbc=jdbc;this.tx=tx;this.gates=gates;this.writer=writer;this.projection=projection;
    }
    public static final class ClaimUnavailable extends RuntimeException{
        private final String reason;private ClaimUnavailable(String reason){super(reason);this.reason=reason;}public String reason(){return reason;}public static ClaimUnavailable consumerDisabled(){return new ClaimUnavailable("WORKFLOW_CONSUMER_DISABLED");}
    }
    public void requireClaimable(UUID run,WorkflowQualificationProof proof){
        requireTransaction();var fence=jdbc.queryForMap("select f.paused,f.invalidated_at from wf_managed_submit_intent i join wf_managed_execution_fence f using(execution_context_id) where i.run_id=?",run);
        if(fence.get("invalidated_at")!=null)throw new ClaimUnavailable("WORKFLOW_EXECUTION_INVALIDATED");
        if(Boolean.TRUE.equals(fence.get("paused")))throw new ClaimUnavailable("WORKFLOW_DISPATCH_PAUSED");
        try{requireQualification(run,proof);}catch(WorkflowMailboxStore.Conflict changed){
            if(!"CAPABILITY_UNVERIFIED".equals(changed.reason()))throw changed;throw new ClaimUnavailable("QUALIFICATION_CHANGED_BEFORE_CLAIM");
        }
    }
    public List<UUID> expiredReservations(int limit){return jdbc.queryForList("select q.run_id from wf_claim_reservation q join wf_managed_submit_intent i using(run_id) join task_run r using(run_id) where q.state='RESERVED' and q.expires_at<=clock_timestamp() and r.state='QUEUED' and r.started_at is null and r.stop_requested_at is null order by q.expires_at,q.run_id limit ?",UUID.class,limit);}
    public boolean renewReservation(UUID run,WorkflowQualificationProof proof,WorkflowWorkspacePreparation.Observed physical){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_RENEWAL_OWNS_TRANSACTION");
        return Boolean.TRUE.equals(tx.execute(s->{var target=targetRun(run);claimPrefix(target.project());jdbc.execute("lock table task_run in exclusive mode");
            requireQualification(run,proof);var input=jdbc.queryForMap("select i.input_digest,x.workspace_id from wf_managed_submit_intent i join wf_execution_context x using(execution_context_id) where run_id=?",run);
            if(!physical.workspaceId().equals(input.get("workspace_id"))||!target.project().equals(physical.projectId())||!target.workflow().equals(physical.workflowId())||!input.get("input_digest").equals(physical.inputDigest()))throw failure("STATE_CONFLICT");
            return jdbc.queryForObject("select wf_managed_renew_reservation(?,?,?,?)",Boolean.class,run,proof.probeId(),proof.assessmentId(),proof.key().fingerprint());
        }));
    }
    public record Target(UUID project,UUID workflow,UUID task,UUID attempt,UUID context,UUID profile,UUID workspace){}
    public static final class ClaimHandle {
        private final UUID run,project,conversation,token,owner;
        private ClaimHandle(UUID run,UUID project,UUID conversation,UUID token,UUID owner){this.run=run;this.project=project;this.conversation=conversation;this.token=token;this.owner=owner;}
        public UUID runId(){return run;}public UUID projectId(){return project;}public UUID conversationId(){return conversation;}
        @Override public String toString(){return "ManagedClaimHandle[runId="+run+", token=<redacted>]";}
    }
    public boolean requiresHandle(UUID run){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_submit_intent where run_id=?)",Boolean.class,run));}
    public void claimPrefix(UUID project){requireTransaction();lifecycle(project);gates.lockInstallationForWriter(writer);writerLease();}
    public Target targetRun(UUID run){UUID workflow=jdbc.queryForObject("select workflow_id from wf_managed_submit_intent where run_id=?",UUID.class,run);return target(workflow).orElseThrow();}
    /** Called only after reservation consumption in the real queue transaction, before first RUNNING. */
    public ClaimHandle claim(UUID run,WorkflowQualificationProof proof){
        requireClaimable(run,proof);var i=jdbc.queryForMap("select * from wf_managed_submit_intent where run_id=?",run);
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_execution_fence where execution_context_id=? and not paused and invalidated_at is null)",Boolean.class,i.get("execution_context_id"))))throw new ClaimUnavailable("WORKFLOW_FENCE_CHANGED_BEFORE_CLAIM");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_claim_reservation r join wf_managed_execution_fence f on f.execution_context_id=? where r.run_id=? and r.state='CONSUMED' and r.consumed_txid=txid_current() and f.invalidated_at is null)",Boolean.class,i.get("execution_context_id"),run)))throw new IllegalStateException("MANAGED_CLAIM_NOT_ATOMIC");
        UUID token=UUID.randomUUID();jdbc.update("insert into wf_managed_dispatch_right(run_id,claim_token,claim_owner,claim_txid) values(?,?,?,txid_current())",run,token,owner);
        return new ClaimHandle(run,(UUID)i.get("project_id"),(UUID)i.get("conversation_id"),token,owner);
    }
    public void requireQualification(UUID run,WorkflowQualificationProof proof){
        requireTransaction();var i=jdbc.queryForMap("select * from wf_managed_submit_intent where run_id=?",run);proof.requireLocked((UUID)i.get("workflow_id"),(UUID)i.get("profile_id"));
        if(!Arrays.equals((byte[])i.get("profile_key"),proof.key().bytes())||!i.get("probe_id").equals(proof.probeId())||!i.get("assessment_id").equals(proof.assessmentId())||!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_execution_fence where execution_context_id=? and invalidated_at is null)",Boolean.class,i.get("execution_context_id"))))throw failure("CAPABILITY_UNVERIFIED");
    }
    /** Definite commit is necessary. A duplicate or unknown commit obtains no IO right. */
    public boolean ownDispatch(ClaimHandle handle){return right(handle,"dispatch_owned_at");}
    public boolean reserveLaunch(ClaimHandle handle,WorkflowQualificationProof proof){return right(handle,"launch_reserved_at",proof);}
    public boolean reserveSend(ClaimHandle handle,WorkflowQualificationProof proof){return right(handle,"send_reserved_at",proof);}
    private boolean right(ClaimHandle h,String column){return right(h,column,null);}
    private boolean right(ClaimHandle h,String column,WorkflowQualificationProof proof){
        if(h==null||!owner.equals(h.owner)||TransactionSynchronizationManager.isActualTransactionActive())return false;
        if(!Set.of("dispatch_owned_at","launch_reserved_at","send_reserved_at").contains(column))throw new IllegalArgumentException();
        return Boolean.TRUE.equals(tx.execute(s->{lifecycle(h.project);writerLease();
            jdbc.queryForList("select run_id from task_run where run_id=? for update",UUID.class,h.run);
            if(proof!=null)requireQualification(h.run,proof);
            String predecessor=switch(column){case "dispatch_owned_at"->"true";case "launch_reserved_at"->"d.dispatch_owned_at is not null";default->"d.launch_reserved_at is not null";};
            return jdbc.update("update wf_managed_dispatch_right d set "+column+"=clock_timestamp() from wf_managed_submit_intent i,wf_managed_execution_fence f,task_run r where d.run_id=? and d.claim_token=? and d.claim_owner=? and d."+column+" is null and d.revoked_at is null and "+predecessor+" and i.run_id=d.run_id and f.execution_context_id=i.execution_context_id and f.invalidated_at is null and r.run_id=d.run_id and r.state='RUNNING' and r.stop_requested_at is null and r.stopped_at is null",h.run,h.token,h.owner)==1;
        }));
    }
    /** The caller takes the actual task_run table lock before this Q invalidation, preserving claim order. */
    public void invalidateProfile(UUID profile,String reason){
        requireTransaction();jdbc.execute("lock table task_run in exclusive mode");
        jdbc.queryForList("select profile_id from wf_profile_stage where profile_id=? for update",UUID.class,profile);
        jdbc.update("update wf_managed_execution_fence f set invalidated_at=coalesce(f.invalidated_at,clock_timestamp()),reason=coalesce(f.reason,?),generation=generation+1 from wf_execution_context x where x.profile_id=? and f.execution_context_id=x.execution_context_id",reason,profile);
        jdbc.update("update wf_claim_reservation r set state='REVOKED' from wf_managed_submit_intent i where i.profile_id=? and i.run_id=r.run_id and r.state in ('PENDING','RESERVED')",profile);
        jdbc.update("update wf_managed_dispatch_right d set revoked_at=coalesce(d.revoked_at,clock_timestamp()) from wf_managed_submit_intent i where i.profile_id=? and i.run_id=d.run_id",profile);
        jdbc.update("insert into wf_managed_stop_effect(run_id,project_id,reason) select run_id,project_id,? from wf_managed_submit_intent where profile_id=? on conflict do nothing",reason,profile);
    }
    public void invalidateCurrentProfile(UUID profile,String reason){var target=jdbc.queryForObject("select workflow_id from wf_profile_snapshot where profile_id=?",UUID.class,profile);var t=target(target).orElseThrow();tx.executeWithoutResult(s->{claimPrefix(t.project());invalidateProfile(profile,reason);});}
    public boolean recordSession(ClaimHandle h,String reference){
        if(h==null||!owner.equals(h.owner)||reference==null||reference.isBlank()||reference.length()>400)return false;
        return Boolean.TRUE.equals(tx.execute(s->jdbc.queryForObject("select wf_managed_session(?,?,?,cast(? as jsonb))",Boolean.class,h.run,h.token,h.owner,JSON.writeValueAsString(reference))));
    }
    public void recordQuestion(ClaimHandle h,Runnable actualRecorder){
        if(h==null||!owner.equals(h.owner))throw new IllegalStateException("MANAGED_QUESTION_HANDLE_MISSING");
        tx.executeWithoutResult(s->{jdbc.queryForList("select run_id from task_run where run_id=? for update",UUID.class,h.run);if(!canAnswerInTransaction(h))throw new IllegalStateException("MANAGED_QUESTION_OWNER_LOST");actualRecorder.run();jdbc.queryForObject("select wf_managed_decision(?,?,?,false)",Boolean.class,h.run,h.token,h.owner);});
    }
    public boolean canAnswer(ClaimHandle h){return h!=null&&owner.equals(h.owner)&&Boolean.TRUE.equals(tx.execute(s->canAnswerInTransaction(h)));}
    private boolean canAnswerInTransaction(ClaimHandle h){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_dispatch_right d join task_run r using(run_id) where d.run_id=? and d.claim_token=? and d.claim_owner=? and d.revoked_at is null and d.send_reserved_at is not null and r.state in ('RUNNING','WAITING') and r.stop_requested_at is null and r.stopped_at is null)",Boolean.class,h.run,h.token,h.owner));}
    public void decisionDelivered(ClaimHandle h){if(h!=null&&owner.equals(h.owner))tx.executeWithoutResult(s->jdbc.queryForObject("select wf_managed_decision(?,?,?,true)",Boolean.class,h.run,h.token,h.owner));}
    public List<UUID> orphanedClaims(){return jdbc.queryForList("select d.run_id from wf_managed_dispatch_right d join task_run r using(run_id) where d.claim_owner<>? and (r.state<>'ENDED' or r.stopped_at is null)",UUID.class,owner);}
    public Optional<Target> target(UUID workflow){return jdbc.query("select project_id,workflow_id,task_id,attempt_id,execution_context_id,profile_id,workspace_id from wf_execution_context where workflow_id=?",(r,n)->new Target(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getObject(5,UUID.class),r.getObject(6,UUID.class),r.getObject(7,UUID.class)),workflow).stream().findFirst();}
    public List<UUID> pendingAdmission(int limit){return jdbc.queryForList("select i.run_id from wf_managed_submit_intent i join wf_claim_reservation r using(run_id) where r.state='PENDING' order by i.created_at,i.run_id limit ?",UUID.class,limit);}
    public UUID freeze(WorkflowMailboxStore.PendingEffect effect,WorkflowQualificationProof proof,WorkflowWorkspacePreparation.Observed physical,JsonNode selection){
        requireTransaction();if(!"ELIGIBILITY".equals(effect.kind()))return null;
        var lease=writerLease();Target target=target(effect.workflowId()).orElseThrow(()->failure("STATE_CONFLICT"));
        var wf=jdbc.queryForMap("select w.*,g.state grant_state from wf_workflow w join wf_authorization_grant g on g.grant_id=w.grant_id where w.workflow_id=? for update of w",target.workflow());
        if(wf.get("deleted_at")!=null||!"ACTIVE".equals(wf.get("lifecycle"))||!"NONE".equals(wf.get("recovery"))||Boolean.TRUE.equals(wf.get("dispatch_paused"))||!"ACTIVE".equals(wf.get("grant_state")))throw failure("STATE_CONFLICT");
        if(jdbc.queryForList("select grant_id from wf_authorization_grant where grant_id=? and state='ACTIVE' for share",UUID.class,wf.get("grant_id")).size()!=1)throw failure("STATE_CONFLICT");
        var budget=jdbc.queryForMap("select * from wf_budget_scope where budget_scope_id=? for update",wf.get("budget_scope_id"));
        jdbc.queryForList("select task_id from wf_task where task_id=? for update",UUID.class,target.task());
        jdbc.queryForList("select binding_id from wf_binding where binding_id=(select binding_id from wf_execution_context where execution_context_id=?) for update",UUID.class,target.context());
        var attempt=jdbc.queryForMap("select * from wf_attempt where attempt_id=? for update",target.attempt());
        if(!"CREATED".equals(attempt.get("lifecycle"))||attempt.get("current_turn_id")!=null)throw failure("STATE_CONFLICT");
        proof.requireLocked(target.workflow(),target.profile());
        var context=jdbc.queryForMap("select x.*,p.input_digest,p.environment_digest,p.state workspace_state,p.record_revision workspace_revision from wf_execution_context x join wf_workspace_preparation p using(workspace_id) where x.execution_context_id=?",target.context());
        if(!target.workspace().equals(physical.workspaceId())||!target.project().equals(physical.projectId())||!target.workflow().equals(physical.workflowId())||!"BOUND".equals(context.get("workspace_state"))||((Number)context.get("workspace_revision")).longValue()!=physical.revision()||!Arrays.equals((byte[])context.get("profile_key"),proof.key().bytes())||!context.get("probe_id").equals(proof.probeId())||!context.get("assessment_id").equals(proof.assessmentId())||!context.get("input_digest").equals(physical.inputDigest())||!context.get("environment_digest").equals("sha256:"+proof.key().environmentSha256()))throw failure("CAPABILITY_UNVERIFIED");
        // The mailbox consumer has decoded and locked this exact event through the frozen decoder.
        var event=jdbc.queryForObject("select event_json::text from wf_event where workflow_id=? and event_id=?",String.class,target.workflow(),effect.eventId());
        UUID queue=UUID.fromString(JSON.readTree(event).path("entity").path("value").path("queueItemId").asString());
        var slot=jdbc.queryForMap("select s.*,m.message_revision,m.body,m.body_digest,l.contract_revision,l.task_id,l.attempt_id from wf_queue_slot s join wf_message_version m using(message_id) join wf_logical_message l on l.logical_message_id=s.logical_message_id where s.queue_item_id=? and s.workflow_id=? for update of s",queue,target.workflow());
        if("STEER_REQUIRED".equals(slot.get("requested_mode")))throw failure("CAPABILITY_UNVERIFIED");
        if(!"QUEUED".equals(slot.get("queue_state"))||!target.task().equals(slot.get("task_id"))||!target.attempt().equals(slot.get("attempt_id"))||!"BOUNDARY_MANIFEST".equals(slot.get("acceptance_mode")))throw failure("STATE_CONFLICT");
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_queue_slot where workflow_id=? and binding_id=? and mailbox_seq<? and queue_state in ('QUEUED','CLAIMED'))",Boolean.class,target.workflow(),slot.get("binding_id"),slot.get("mailbox_seq"))))throw failure("STATE_CONFLICT");
        int remaining=((Number)budget.get("max_calls")).intValue()-((Number)budget.get("used_calls")).intValue()-((Number)budget.get("reserved_calls")).intValue();
        if (remaining < 1) {
            gates.projectUnclaimedDelivery(lease, target.workflow(), queue, "BUDGET_EXHAUSTED");
            return null;
        }
        if (budget.get("max_cost") != null || budget.get("max_context_tokens") != null)
            throw failure("BUDGET_EXHAUSTED");
        UUID run=UUID.randomUUID(),turn=UUID.randomUUID();
        UUID conversation=(UUID)context.get("conversation_id"),binding=(UUID)context.get("binding_id");long generation=((Number)context.get("binding_generation")).longValue();
        var assignment=JSON.createObjectNode().put("schemaVersion",1).put("runId",run.toString()).put("turnId",turn.toString()).put("taskId",target.task().toString()).put("attemptId",target.attempt().toString()).put("executionContextId",target.context().toString()).put("messageId",slot.get("message_id").toString()).put("messageRevision",slot.get("message_revision").toString()).put("bindingGeneration",Long.toString(generation)).put("contractRevision",slot.get("contract_revision").toString()).put("inputDigest",physical.inputDigest()).put("environmentDigest",context.get("environment_digest").toString()).put("message",slot.get("body").toString());
        assignment.set("contract",JSON.readTree(jdbc.queryForObject("select contract_json::text from wf_task_contract_snapshot where task_id=?",String.class,target.task())));
        String digest=WorkflowJcs.digest(assignment);
        String prompt="Execute this immutable assignment in the current workspace. At the terminal boundary return one complete JSON object with schemaVersion=1, acceptedAssignmentDigest=\""+digest+"\", complete=true, and result containing the actual artifacts and validation evidence. result.artifacts must be an array of objects {path,size,sha256} with confined relative paths, decimal integer byte size and lowercase SHA256. result.validation is developer self-validation, never independent QA. A native delivery ACK is not assignment acceptance.\n"+WorkflowJcs.canonical(assignment);
        // This is a newly allocated managed conversation, never an ordinary source or an old identity.
        jdbc.update("insert into conversation(conversation_id,project_id,provider_id,title,title_source,recovery_config,execution_state,model_id,thought_level) values(?,?,?,'Workflow execution','AUTO',cast(? as jsonb),'LOCKED',?,?) on conflict(conversation_id) do nothing",conversation,target.project(),selection.path("providerId").asString(),selection.toString(),selection.path("model").asString(),selection.path("thoughtLevel").asString(null));
        jdbc.update("insert into wf_managed_conversation(conversation_id,execution_context_id,project_id,workflow_id,binding_id,binding_generation) values(?,?,?,?,?,?)",conversation,target.context(),target.project(),target.workflow(),binding,generation);
        jdbc.update("insert into wf_managed_execution_fence(execution_context_id) values(?)",target.context());
        jdbc.update("insert into wf_turn(turn_id,attempt_id,run_id,purpose,ordinal) values(?,?,?,'RECEIVE_AND_EXECUTE',1)",turn,target.attempt(),run);
        jdbc.update("insert into wf_managed_submit_intent(run_id,turn_id,queue_item_id,execution_context_id,project_id,workflow_id,task_id,attempt_id,conversation_id,binding_id,binding_generation,contract_revision,message_id,message_revision,body_digest,input_digest,environment_digest,profile_id,profile_key,key_sha256,probe_id,assessment_id,observation_sha256,review_sha256,prompt,selection,assignment,assignment_digest) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),cast(? as jsonb),?)",run,turn,queue,target.context(),target.project(),target.workflow(),target.task(),target.attempt(),conversation,binding,generation,slot.get("contract_revision"),slot.get("message_id"),slot.get("message_revision"),slot.get("body_digest"),physical.inputDigest(),context.get("environment_digest"),target.profile(),proof.key().bytes(),proof.key().fingerprint(),proof.probeId(),proof.assessmentId(),proof.observationSha256(),proof.reviewSha256(),prompt,selection.toString(),WorkflowJcs.canonical(assignment),digest);
        jdbc.update("insert into wf_claim_reservation(run_id,project_id,conversation_id,workflow_id,task_id,attempt_id,turn_id,binding_id,binding_generation,fence_generation,contract_revision,fence_contract_revision,state,expires_at) values(?,?,?,?,?,?,?,?,?,?,?,?, 'PENDING',clock_timestamp()+(? * interval '1 millisecond'))",run,target.project(),conversation,target.workflow(),target.task(),target.attempt(),turn,binding,generation,generation,slot.get("contract_revision"),slot.get("contract_revision"),initialLeaseMillis);
        for(String resource:List.of("binding:"+binding,"workspace:"+context.get("workspace_id")).stream().sorted().toList()){
            jdbc.update("insert into wf_claim_resource(resource_key) values(?) on conflict do nothing",resource);
            jdbc.update("insert into wf_claim_reservation_resource(run_id,resource_key) values(?,?)",run,resource);
        }
        jdbc.update("update wf_budget_scope set reserved_calls=reserved_calls+1,revision=revision+1 where budget_scope_id=?",wf.get("budget_scope_id"));
        jdbc.update("update wf_attempt set lifecycle='ADMITTED',current_turn_id=?,entity_revision=entity_revision+1 where attempt_id=?",turn,target.attempt());
        jdbc.update("update wf_task set lifecycle='ACTIVE',entity_revision=entity_revision+1 where task_id=?",target.task());
        jdbc.update("update wf_queue_slot set queue_state='CLAIMED',queue_revision=queue_revision+1 where queue_item_id=?",queue);
        projection.turn(target.workflow(),turn,lease);projection.binding(target.workflow(),binding,lease);projection.task(target.workflow(),target.task(),lease);projection.attempt(target.workflow(),target.attempt(),lease);projection.workflow(target.workflow(),lease);
        return run;
    }
    public RunJournal.Admission admission(UUID run){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_ADMISSION_MUST_BE_INDEPENDENT");
        return jdbc.queryForObject("select * from wf_managed_submit_intent where run_id=?",(r,n)->new RunJournal.Admission(run,r.getObject("project_id",UUID.class),r.getObject("conversation_id",UUID.class),r.getString("prompt"),JSON.readTree(r.getString("selection")),"workflow-run:"+run,"agentsmaster-"+run,null),run);
    }
    public void confirm(UUID run,RunJournal.Reservation admission){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_CONFIRMATION_OWNS_TRANSACTION");
        UUID project=admission.projectId();tx.executeWithoutResult(s->{lifecycle(project);writerLease();
            var i=jdbc.queryForMap("select * from wf_managed_submit_intent where run_id=?",run);
            jdbc.queryForList("select workflow_id from wf_workflow where workflow_id=? for update",UUID.class,i.get("workflow_id"));
            if(!run.equals(admission.runId())||!i.get("project_id").equals(project)||!i.get("conversation_id").equals(admission.conversationId()))throw new IllegalStateException("MANAGED_ADMISSION_SCOPE_MISMATCH");
            if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from task_run where run_id=? and project_id=? and conversation_id=? and user_text=? and frozen_selection=cast(? as jsonb) and idempotency_key=?)",Boolean.class,run,project,i.get("conversation_id"),i.get("prompt"),i.get("selection").toString(),"workflow-run:"+run)))throw new IllegalStateException("MANAGED_ADMISSION_FACT_MISMATCH");
            jdbc.update("update wf_claim_reservation set state='RESERVED' where run_id=? and state='PENDING'",run);
        });
    }
    private void lifecycle(UUID project){jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))","conversation-lifecycle:"+project);}
    private void requireTransaction(){if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("MANAGED_FREEZE_REQUIRES_STATE_TRANSACTION");}
    private static WorkflowMailboxStore.Conflict failure(String reason){return new WorkflowMailboxStore.Conflict(reason,null,null);}
    private WorkflowFormatGateRepository.WriterLease writerLease(){gates.lockInstallationForWriter(writer);return gates.lockWriter(writer);}
}
