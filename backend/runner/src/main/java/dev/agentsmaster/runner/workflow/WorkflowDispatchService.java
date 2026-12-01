package dev.agentsmaster.runner.workflow;

import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.persistence.workflow.qualification.*;
import dev.agentsmaster.runner.workflow.qualification.HostQualificationProvider;
import dev.agentsmaster.runner.queue.*;
import dev.agentsmaster.runner.run.*;
import dev.agentsmaster.runner.exec.DecisionRecorder;
import dev.agentsmaster.runtime.process.LaunchSpec;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Durable handoff/once-IO consumer. Native IO remains in RunDispatcher after definite commit. */
public final class WorkflowDispatchService implements AutoCloseable {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcTemplate jdbc;private final ManagedExecutionRepository repository;private final HostQualificationProvider host;
    private final ProfileQualificationRepository qualification;private final WorkflowWorkspacePreparation workspaces;
    private final WorkflowMailboxStore mailbox;private final ManagedRunAdmissionBridge admission;private final ManagedClaimAuthorizer claims;
    private final RunTerminalConsumer terminal;private final WorkflowControlProcessor controls;private final boolean enabled;
    private BooleanSupplier inventory=()->false;
    private final java.util.concurrent.locks.ReentrantReadWriteLock lifecycle=new java.util.concurrent.locks.ReentrantReadWriteLock();private final WorkflowRunDeadlines deadlines;private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
    public WorkflowDispatchService(JdbcTemplate jdbc,ManagedExecutionRepository repository,HostQualificationProvider host,
            ProfileQualificationRepository qualification,WorkflowWorkspacePreparation workspaces,WorkflowMailboxStore mailbox,
            ManagedRunAdmissionBridge admission,ManagedClaimAuthorizer claims,RunTerminalConsumer terminal,
            WorkflowControlProcessor controls,JdbcRunQueue queue,RunDispatcher dispatcher,WorkflowExecutionPreparation preparation,boolean enabled){
        this.jdbc=jdbc;this.repository=repository;this.host=host;this.qualification=qualification;this.workspaces=workspaces;
        this.mailbox=mailbox;this.admission=admission;this.claims=claims;this.terminal=terminal;this.controls=controls;this.enabled=enabled;this.deadlines=new WorkflowRunDeadlines(controls::deadline);terminal.onClosed(deadlines::cancel);
        claims.enabledWhen(()->!this.closed.get()&&this.enabled&&this.inventory.getAsBoolean());queue.managedClaimsWith(claims);dispatcher.workflowWith(this);
        qualification.executionMutationWith(key->repository.invalidateProfile(key.profileId(),"QUALIFICATION_EVIDENCE_CHANGED"));
    }
    public int pendingDeadlines(){return deadlines.pending();}
    @Override public void close(){closed.set(true);lifecycle.writeLock().lock();try{deadlines.close();}finally{lifecycle.writeLock().unlock();}}
    public void inventoryWith(BooleanSupplier actual){inventory=Objects.requireNonNull(actual);}
    public boolean requiresHandle(UUID run){return repository.requiresHandle(run);}
    public boolean own(QueueEntry entry){lifecycle.readLock().lock();try{return !closed.get()&&ownOpen(entry);}finally{lifecycle.readLock().unlock();}}
    private boolean ownOpen(QueueEntry entry){
        if(closed.get())return false;
        var h=entry.managedExecution();if(h==null||!entry.runId().equals(h.runId())||!entry.projectId().equals(h.projectId())||!entry.conversationId().equals(h.conversationId()))return false;
        try{if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from task_run where run_id=? and project_id=? and conversation_id=? and admission_seq=?)",Boolean.class,entry.runId(),entry.projectId(),entry.conversationId(),entry.admissionSeq())))return false;boolean won=repository.ownDispatch(h);if(won){
            Long remaining=jdbc.queryForObject("select least(86400000,greatest(0,ceil("+WorkflowRunDeadlines.REMAINING_MS+")))::bigint "
                +WorkflowRunDeadlines.RUN_BUDGET+" where r.run_id=?",Long.class,h.runId());
            deadlines.schedule(h.runId(),java.time.Duration.ofMillis(remaining));
        }return won;}catch(RuntimeException unknownCommit){return false;}
    }
    public LaunchSpec launch(QueueEntry entry)throws Exception{return claims.prepare(entry.runId()).current().launch();}
    public boolean reserveLaunch(QueueEntry entry){return reserve(entry,false);}
    public boolean reserveSend(QueueEntry entry){return reserve(entry,true);}
    private boolean reserve(QueueEntry entry,boolean send){lifecycle.readLock().lock();try{return !closed.get()&&reserveOpen(entry,send);}finally{lifecycle.readLock().unlock();}}
    private boolean reserveOpen(QueueEntry entry,boolean send){
        if(closed.get())return false;
        try{var prepared=claims.prepare(entry.runId());boolean won=send?repository.reserveSend(entry.managedExecution(),prepared.proof()):repository.reserveLaunch(entry.managedExecution(),prepared.proof());if(won)terminal.projectDelivery(entry.runId());return won;}
        catch(Exception unavailable){return false;} // A failed/unknown commit never authorizes external IO.
    }
    public void deliveryEvidence(UUID run){terminal.projectDelivery(run);}
    public boolean recordSession(QueueEntry entry,String ref){return repository.recordSession(entry.managedExecution(),ref);}
    public void recordQuestion(QueueEntry entry,DecisionRecorder recorder,JsonNode payload){repository.recordQuestion(entry.managedExecution(),()->recorder.record(entry.runId(),payload));}
    public boolean canAnswer(UUID run,ManagedExecutionRepository.ClaimHandle handle){
        if(!repository.requiresHandle(run))return true;
        return handle!=null&&run.equals(handle.runId())&&currentKeyQualified(run)&&repository.canAnswer(handle);
    }
    private boolean currentKeyQualified(UUID run){
        try{byte[] bytes=jdbc.queryForObject("select profile_key from wf_managed_submit_intent where run_id=?",byte[].class,run);
            var key=JSON.readValue(bytes,ExecutionProfileKey.class);return host.requireExact(key).qualified();
        }catch(RuntimeException unavailable){return false;}
    }
    public void decisionDelivered(ManagedExecutionRepository.ClaimHandle handle){repository.decisionDelivered(handle);}
    /** Existing recovery tick is the scheduler; no second queue or background native launcher. */
    public void recover(RunCleanupService cleanup){lifecycle.readLock().lock();try{if(!closed.get())recoverOpen(cleanup);}finally{lifecycle.readLock().unlock();}}
    private void recoverOpen(RunCleanupService cleanup){
        if(closed.get())return;
        for(UUID profile:jdbc.queryForList("select distinct i.profile_id from wf_managed_submit_intent i join task_run r using(run_id) join wf_managed_execution_fence f using(execution_context_id) where f.invalidated_at is null and (r.state<>'ENDED' or (r.started_at is not null and r.stopped_at is null))",UUID.class)){
            var runs=jdbc.queryForList("select run_id from wf_managed_submit_intent where profile_id=? order by created_at limit 1",UUID.class,profile);
            if(!runs.isEmpty()&&!currentKeyQualified(runs.getFirst()))repository.invalidateCurrentProfile(profile,"CURRENT_EXECUTION_KEY_UNQUALIFIED");
        }
        controls.recover();terminal.recover(64);workspaces.recoverCleanup(jdbc,64);
        if(!inventory.getAsBoolean())return;
        for(UUID run:repository.orphanedClaims())cleanup.registerEnding(run,new dev.agentsmaster.runner.exec.SettlementIntent(dev.agentsmaster.domain.RunEndReason.UNKNOWN,"managed_claim_handle_lost",null),RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);
        if(!enabled)return;
        admission.recover(64);
        for(UUID run:repository.expiredReservations(64)){
            try{claims.renewExpired(run);}
            catch(WorkflowMailboxStore.Conflict unavailable){/* Fence/qualification rejection retains the original run for control/stop recovery. */}
            catch(Exception unavailable){System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Managed renewal retained for "+run,unavailable);}
        }
        for(var effect:mailbox.pending(64)){
            if(!"ELIGIBILITY".equals(effect.kind())){
                UUID project=jdbc.queryForObject("select project_id from wf_workflow where workflow_id=?",UUID.class,effect.workflowId());
                mailbox.consumeEffect(project,effect.workflowId(),effect.effectId(),"MANAGED_T2",ignored->{});continue;
            }
            var target=repository.target(effect.workflowId());if(target.isEmpty())continue;var t=target.get();
            try{
                var current=host.load(t.profile());var proof=WorkflowQualificationProof.capture(jdbc,qualification,current.key());
                var physical=workspaces.recheck(t.project(),t.workflow(),t.workspace());
                var selection=JSON.createObjectNode().put("providerId",current.key().providerId()).put("model",current.key().modelId()).put("approvalPolicy",current.approvalPolicy()).put("sandbox",current.sandbox());
                if(current.approvalMode()!=null)selection.put("approvalMode",current.approvalMode());
                if(current.thoughtLevel()==null)selection.putNull("thoughtLevel");else selection.put("thoughtLevel",current.thoughtLevel());
                UUID run = mailbox.freezeEligible(t.project(), t.workflow(), effect.effectId(),
                    actual -> repository.freeze(actual, proof, physical, selection));
                if (run != null) admission.admit(run);
            }catch(WorkflowMailboxStore.Conflict ineligible){/* Unconsumed durable effect remains pending, including FIFO blockers. */}
            catch(Exception unavailable){System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Managed handoff retained for "+effect.effectId(),unavailable);}
        }
    }
}
