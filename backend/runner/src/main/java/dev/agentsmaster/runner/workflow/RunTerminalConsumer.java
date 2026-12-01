package dev.agentsmaster.runner.workflow;
import dev.agentsmaster.persistence.workflow.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
/** Independent terminal/real-stop effects. No workflow locks on the native journal transaction. */
public final class RunTerminalConsumer {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final WorkflowFormatGateRepository gates;private final WorkflowWriterContext writer;
    private final WorkflowWorkspacePreparation workspaces;private final WorkflowExecutionProjection projection;
    public RunTerminalConsumer(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowWorkspacePreparation workspaces,WorkflowExecutionProjection projection){this.jdbc=jdbc;this.tx=tx;this.gates=gates;this.writer=writer;this.workspaces=workspaces;this.projection=projection;}
    private java.util.function.Consumer<UUID> closed=run->{};
    public void onClosed(java.util.function.Consumer<UUID> actual){closed=Objects.requireNonNull(actual);}
    public void projectDelivery(UUID run){
        var t=jdbc.queryForMap("select i.*,x.workspace_id from wf_managed_submit_intent i join wf_execution_context x using(execution_context_id) where run_id=?",run);
        tx.executeWithoutResult(s->{UUID project=(UUID)t.get("project_id"),workflow=(UUID)t.get("workflow_id");jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))","conversation-lifecycle:"+project);var lease=writerLease();
            jdbc.queryForList("select workflow_id from wf_workflow where workflow_id=? for update",UUID.class,workflow);
            if(jdbc.update("update wf_attempt set lifecycle='ACTIVE',entity_revision=entity_revision+1 where attempt_id=? and lifecycle='ADMITTED' and exists(select 1 from task_run where run_id=? and state in ('RUNNING','WAITING'))",t.get("attempt_id"),run)==1)projection.attempt(workflow,(UUID)t.get("attempt_id"),lease);
            projection.delivery(workflow,run,lease);projection.workspace(workflow,(UUID)t.get("workspace_id"),lease);projection.workflow(workflow,lease);
        });
    }
    public void recover(int limit){
        jdbc.update("insert into wf_managed_terminal_effect(run_id,terminal_revision) select r.run_id,r.revision from task_run r join wf_managed_submit_intent i using(run_id) where r.state='ENDED' on conflict do nothing");
        for(UUID run:jdbc.queryForList("select e.run_id from wf_managed_terminal_effect e join task_run r using(run_id) where e.stop_consumed_at is null order by e.created_at,e.run_id limit ?",UUID.class,limit)){
            try{consume(run);}catch(Exception unavailable){System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Managed terminal retained for "+run,unavailable);}
        }
    }
    private final Object[] closeoutGates=java.util.stream.Stream.generate(Object::new).limit(64).toArray();
    public void consume(UUID run)throws Exception{synchronized(closeoutGates[(run.hashCode()&Integer.MAX_VALUE)%closeoutGates.length]){consumeOnce(run);}}
    private void consumeOnce(UUID run)throws Exception{
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_terminal_effect where run_id=? and stop_consumed_at is not null)",Boolean.class,run))){closed.accept(run);return;}
        var peek=jdbc.queryForMap("select i.*,r.started_at,r.stopped_at from wf_managed_submit_intent i join task_run r using(run_id) where i.run_id=?",run);
        boolean stopped=peek.get("started_at")==null||peek.get("stopped_at")!=null;
        // File/manifest publication happens only after real stop; no file IO while state locks are held.
        WorkflowResultSnapshot snapshot=stopped?WorkflowResultSnapshot.capture(jdbc,workspaces,run):null;
        var consumed=new java.util.concurrent.atomic.AtomicBoolean();
        tx.executeWithoutResult(s->{
            UUID project=(UUID)peek.get("project_id"),workflow=(UUID)peek.get("workflow_id"),task=(UUID)peek.get("task_id"),attempt=(UUID)peek.get("attempt_id");
            jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))","conversation-lifecycle:"+project);var lease=writerLease();
            var wf=jdbc.queryForMap("select * from wf_workflow where workflow_id=? for update",workflow);
            jdbc.queryForList("select grant_id from wf_authorization_grant where grant_id=? for share",UUID.class,wf.get("grant_id"));
            jdbc.queryForList("select budget_scope_id from wf_budget_scope where budget_scope_id=? for update",UUID.class,wf.get("budget_scope_id"));
            jdbc.queryForList("select task_id from wf_task where task_id=? for update",UUID.class,task);
            jdbc.queryForList("select binding_id from wf_binding where binding_id=? for update",UUID.class,peek.get("binding_id"));
            var a=jdbc.queryForMap("select * from wf_attempt where attempt_id=? for update",attempt);
            var effect=jdbc.queryForMap("select * from wf_managed_terminal_effect where run_id=? for update",run);if(effect.get("stop_consumed_at")!=null){consumed.set(true);return;}
            var r=jdbc.queryForMap("select * from task_run where run_id=?",run);if(!"ENDED".equals(r.get("state")))throw new IllegalStateException("TERMINAL_EFFECT_NOT_TERMINAL");
            if(r.get("started_at")!=null&&r.get("stopped_at")==null){
                if(jdbc.update("update wf_attempt set lifecycle='STOPPING',entity_revision=entity_revision+1 where attempt_id=? and lifecycle in ('ADMITTED','ACTIVE')",attempt)==1){projection.attempt(workflow,attempt,lease);projection.workflow(workflow,lease);}return;
            }
            if(snapshot==null||!run.equals(snapshot.runId()))throw new IllegalStateException("TERMINAL_FILES_MUST_BE_PREPARED");
            boolean cancelled="CANCELLING".equals(wf.get("lifecycle"))||"CANCELLED".equals(wf.get("outcome"));boolean accepted=snapshot.valid()&&!cancelled;
            var reason=cancelled?null:snapshot.businessRejectionReason();
            jdbc.update("insert into wf_managed_execution_closeout(run_id,final_input_digest,business_rejection_reason) values(?,?,?) on conflict do nothing",
                run,snapshot.finalInputDigest(),reason==null?null:reason.name());
            if(accepted){
                var receipt=JSON.createObjectNode().put("messageId",peek.get("message_id").toString()).put("messageRevision",peek.get("message_revision").toString()).put("taskId",task.toString()).put("attemptId",attempt.toString()).put("contractRevision",peek.get("contract_revision").toString()).put("inputDigest",peek.get("input_digest").toString()).put("bindingGeneration",peek.get("binding_generation").toString()).put("receivedAt",java.time.Instant.now().toString()).put("source","BOUNDARY_MANIFEST");
                jdbc.update("insert into wf_managed_result(run_id,result_id,manifest,manifest_digest,artifact_manifest,source_revision,input_digest,environment_digest,acceptance_receipt) values(?,?,cast(? as jsonb),?,cast(? as jsonb),?,?,?,cast(? as jsonb)) on conflict(run_id) do nothing",run,snapshot.resultId(),snapshot.manifest().toString(),WorkflowJcs.digest(snapshot.manifest()),snapshot.artifacts().toString(),snapshot.sourceRevision(),peek.get("input_digest"),peek.get("environment_digest"),receipt.toString());
            }
            if(effect.get("consumed_at")==null){
                boolean sent=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_dispatch_right where run_id=? and send_reserved_at is not null)",Boolean.class,run));
                if(jdbc.update("update wf_budget_scope set reserved_calls=reserved_calls-1,used_calls=used_calls+?,revision=revision+1 where budget_scope_id=? and reserved_calls>0",sent?1:0,wf.get("budget_scope_id"))!=1)throw new IllegalStateException("TERMINAL_CALL_RESERVATION_MISSING");
            }
            jdbc.update("update wf_claim_resource set holder_run_id=null,holder_project_id=null where holder_run_id=?",run);
            String outcome=cancelled?"CANCELLED":accepted?"COMPLETED":"FAILED";
            jdbc.update("update wf_attempt set lifecycle='ENDED',outcome=?,execution_closed=true,entity_revision=entity_revision+1 where attempt_id=? and lifecycle<>'ENDED'",outcome,attempt);
            jdbc.update("update wf_attempt set execution_closed=true,entity_revision=entity_revision+1 where attempt_id=? and lifecycle='ENDED' and not execution_closed",attempt);
            if(!cancelled){jdbc.update("update wf_task set lifecycle=?,outcome=?,entity_revision=entity_revision+1 where task_id=? and lifecycle<>'ENDED'",accepted?"REVIEW_PENDING":"ENDED",accepted?null:"FAILED",task);jdbc.update("update wf_workflow set phase='VALIDATION',entity_revision=entity_revision+1 where workflow_id=? and lifecycle='ACTIVE'",workflow);}
            jdbc.update("update wf_queue_slot set queue_state='SETTLED',queue_revision=queue_revision+1 where queue_item_id=? and queue_state='CLAIMED'",peek.get("queue_item_id"));
            jdbc.update("update wf_managed_terminal_effect set consumed_at=coalesce(consumed_at,clock_timestamp()),stop_consumed_at=clock_timestamp() where run_id=?",run);
            consumed.set(true);
            projection.task(workflow,task,lease);projection.attempt(workflow,attempt,lease);projection.delivery(workflow,run,lease);projection.workspace(workflow,jdbc.queryForObject("select workspace_id from wf_execution_context where attempt_id=?",UUID.class,attempt),lease);projection.workflow(workflow,lease);
        });
        if(consumed.get())closed.accept(run);
    }
    private WorkflowFormatGateRepository.WriterLease writerLease(){gates.lockInstallationForWriter(writer);return gates.lockWriter(writer);}
}
