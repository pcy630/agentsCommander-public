package dev.agentsmaster.runner.workflow;
import dev.agentsmaster.persistence.workflow.*;
import dev.agentsmaster.runner.run.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
/** DB application is distinct from the control receipt and from each independently proven stop. */
public final class WorkflowControlProcessor {
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final WorkflowMailboxStore mailbox;
    private final WorkflowFormatGateRepository gates;private final WorkflowWriterContext writer;private final WorkflowExecutionProjection projection;private final RunStopService stops;private final RunCleanupService cleanup;
    public WorkflowControlProcessor(JdbcTemplate jdbc,TransactionTemplate tx,WorkflowMailboxStore mailbox,WorkflowFormatGateRepository gates,WorkflowWriterContext writer,WorkflowExecutionProjection projection,RunStopService stops,RunCleanupService cleanup){this.jdbc=jdbc;this.tx=tx;this.mailbox=mailbox;this.gates=gates;this.writer=writer;this.projection=projection;this.stops=stops;this.cleanup=cleanup;}
    public void deadline(UUID run){stopExpired(run);if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_stop_effect where run_id=? and completed_at is null)",Boolean.class,run)))stopActual(run);}
    private void stopExpired(UUID run) {
        String sql="insert into wf_managed_stop_effect(run_id,project_id,reason) select r.run_id,r.project_id,'WALL_BUDGET_EXHAUSTED' "
            +WorkflowRunDeadlines.RUN_BUDGET+" where r.started_at is not null and r.stopped_at is null and "
            +WorkflowRunDeadlines.REMAINING_MS+"<=0";
        if(run==null)jdbc.update(sql+" on conflict do nothing");
        else jdbc.update(sql+" and r.run_id=? on conflict do nothing",run);
    }
    private void stopActual(UUID run){
        stops.stop(run);
        if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from task_run where run_id=? and state='ENDED' and started_at is not null and stopped_at is null)",Boolean.class,run))){cleanup.registerEnding(run,null,RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);cleanup.retryNow(run);}
    }
    public void recover(){
        for(var control:mailbox.pendingControls(64)){
            mailbox.handoffControl(control.projectId(),control.workflowId(),control.effectId(),"WORKFLOW_CONTROL",actual->{
                var lease=writerLease();
                long sequence=jdbc.queryForObject("select control_seq from wf_control_event where event_id=?",Long.class,actual.eventId());
                Long prior=jdbc.queryForObject("select coalesce(max(control_seq),0) from wf_managed_control_application where workflow_id=?",Long.class,actual.workflowId());
                jdbc.update("insert into wf_managed_control_application(effect_id,workflow_id,control_seq,command_type) values(?,?,?,?)",actual.effectId(),actual.workflowId(),sequence,actual.type());
                if(sequence>prior){
                    String life=jdbc.queryForObject("select lifecycle from wf_workflow where workflow_id=?",String.class,actual.workflowId());
                    switch(actual.type()){
                        case "PAUSE_DISPATCH"->{if("ACTIVE".equals(life))jdbc.update("update wf_workflow set dispatch_paused=true,entity_revision=entity_revision+1 where workflow_id=? and not dispatch_paused",actual.workflowId());}
                        case "RESUME_DISPATCH"->{if("ACTIVE".equals(life))jdbc.update("update wf_workflow set dispatch_paused=false,entity_revision=entity_revision+1 where workflow_id=? and dispatch_paused and recovery='NONE'",actual.workflowId());}
                        case "CANCEL_WORKFLOW"->{
                            if(!"ENDED".equals(life)){
                                // V52 trigger serializes normal invalidation with the actual claim table.
                                jdbc.update("update wf_workflow set lifecycle='CANCELLING',dispatch_paused=true,entity_revision=entity_revision+1 where workflow_id=? and lifecycle<>'CANCELLING'",actual.workflowId());
                                jdbc.update("update wf_task set lifecycle='CANCELLING',entity_revision=entity_revision+1 where workflow_id=? and lifecycle not in ('CANCELLING','ENDED')",actual.workflowId());
                                jdbc.update("update wf_attempt set lifecycle='STOPPING',entity_revision=entity_revision+1 where workflow_id=? and lifecycle not in ('STOPPING','ENDED')",actual.workflowId());
                                gates.expireUnclaimedForCancellation(lease, actual.workflowId());
                            }
                        }
                        default->throw new IllegalStateException("CONTROL_NOT_IMPLEMENTED");
                    }
                    projection.workflow(actual.workflowId(),lease);
                }
            });
        }
        // The deadline requests a real stop, never a fabricated terminal or stopped_at.
        stopExpired(null);
        for(UUID run:jdbc.queryForList("select run_id from wf_managed_stop_effect where completed_at is null order by created_at,run_id limit 64",UUID.class)){
            // RunStopService owns the normal gate and actual supervisor/cleanup protocol.
            stopActual(run);
            jdbc.update("update wf_managed_stop_effect e set completed_at=clock_timestamp() from task_run r where r.run_id=e.run_id and e.run_id=? and r.state='ENDED' and (r.started_at is null or r.stopped_at is not null)",run);
        }
        recoverCancelledMailboxes();
        closeNeverAdmitted();
    }

    private void recoverCancelledMailboxes() {
        var workflows = jdbc.query("""
            select w.workflow_id, w.project_id from wf_workflow w
            where (w.lifecycle='CANCELLING' or (w.lifecycle='ENDED' and w.outcome='CANCELLED'))
              and exists (select 1 from wf_queue_slot q where q.workflow_id=w.workflow_id
                and q.queue_state='QUEUED'
                and not exists (select 1 from wf_managed_submit_intent i where i.queue_item_id=q.queue_item_id))
            order by w.workflow_id
            """, (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getObject(2, UUID.class)));
        for (var workflow : workflows) {
            tx.executeWithoutResult(status -> {
                jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))",
                    "conversation-lifecycle:" + workflow.getValue());
                gates.expireUnclaimedForCancellation(writerLease(), workflow.getKey());
            });
        }
    }
    private void closeNeverAdmitted(){
        var workflows=jdbc.queryForList("select workflow_id from wf_workflow where lifecycle='CANCELLING' order by workflow_id",UUID.class);
        for(UUID workflow:workflows){
            UUID project=jdbc.queryForObject("select project_id from wf_workflow where workflow_id=?",UUID.class,workflow);
            tx.executeWithoutResult(s->{jdbc.queryForList("select pg_advisory_xact_lock_shared(hashtextextended(?,0))","conversation-lifecycle:"+project);var lease=writerLease();
                jdbc.queryForList("select workflow_id from wf_workflow where workflow_id=? for update",UUID.class,workflow);
                jdbc.execute("lock table task_run in exclusive mode");
                if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_turn tr join wf_attempt a using(attempt_id) left join task_run r using(run_id) where a.workflow_id=? and ((r.run_id is null and not exists(select 1 from wf_managed_submit_intent where run_id=tr.run_id)) or (r.run_id is not null and (r.state<>'ENDED' or (r.started_at is not null and r.stopped_at is null)))))",Boolean.class,workflow)))return;
                var abandoned=jdbc.queryForList("insert into wf_managed_abandoned_intent(run_id) select i.run_id from wf_managed_submit_intent i join wf_claim_reservation q using(run_id) where i.workflow_id=? and q.state='REVOKED' and not exists(select 1 from task_run where run_id=i.run_id) on conflict do nothing returning run_id",UUID.class,workflow);
                if(!abandoned.isEmpty()){
                    UUID budget=jdbc.queryForObject("select budget_scope_id from wf_workflow where workflow_id=?",UUID.class,workflow);
                    if(jdbc.update("update wf_budget_scope set reserved_calls=reserved_calls-?,revision=revision+1 where budget_scope_id=? and reserved_calls>=?",abandoned.size(),budget,abandoned.size())!=1)throw new IllegalStateException("ABANDONED_CALL_RESERVATION_MISSING");
                    jdbc.update("update wf_managed_stop_effect e set completed_at=clock_timestamp() from wf_managed_abandoned_intent a where e.run_id=a.run_id and e.project_id=? and e.completed_at is null",project);
                }
                if(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_managed_submit_intent i where i.workflow_id=? and not exists(select 1 from task_run where run_id=i.run_id) and not exists(select 1 from wf_managed_abandoned_intent where run_id=i.run_id))",Boolean.class,workflow)))return;
                // No run, or every run has terminal+real stop. New/never-admitted attempts are not old-run recovery.
                jdbc.update("update wf_attempt set lifecycle='ENDED',outcome='CANCELLED',execution_closed=true,entity_revision=entity_revision+1 where workflow_id=? and lifecycle<>'ENDED'",workflow);
                jdbc.update("update wf_task set lifecycle='ENDED',outcome='CANCELLED',entity_revision=entity_revision+1 where workflow_id=? and lifecycle<>'ENDED'",workflow);
                jdbc.update("update wf_workflow set lifecycle='ENDED',outcome='CANCELLED',entity_revision=entity_revision+1 where workflow_id=? and lifecycle='CANCELLING'",workflow);
                for(UUID task:jdbc.queryForList("select task_id from wf_task where workflow_id=? and exists(select 1 from wf_task_contract_snapshot c where c.task_id=wf_task.task_id) order by task_id",UUID.class,workflow))projection.task(workflow,task,lease);
                for(UUID attempt:jdbc.queryForList("select attempt_id from wf_attempt where workflow_id=? and exists(select 1 from wf_execution_context x where x.attempt_id=wf_attempt.attempt_id) order by attempt_id",UUID.class,workflow))projection.attempt(workflow,attempt,lease);
                projection.workflow(workflow,lease);
            });
        }
    }
    private WorkflowFormatGateRepository.WriterLease writerLease(){gates.lockInstallationForWriter(writer);return gates.lockWriter(writer);}
}
