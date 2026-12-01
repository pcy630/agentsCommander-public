-- Only newly classified closeouts carry a reason. Historical deliveries retain their frozen shape.
alter table wf_managed_execution_closeout add column business_rejection_reason text
    check (business_rejection_reason in ('ARTIFACT_FILE_MISSING','MANIFEST_INCOMPLETE','ARTIFACT_BUDGET_EXCEEDED'));

create or replace function wf_preparation_projection_value(p_workflow uuid,p_kind text,p_entity uuid) returns jsonb language plpgsql stable as $$
declare value jsonb;
begin
 if not exists(select 1 from wf_profile_stage where workflow_id=p_workflow) and not exists(select 1 from wf_managed_control_application where workflow_id=p_workflow) then return null;end if;
 if p_kind='WORKFLOW' then
  select jsonb_build_object('workflowId',w.workflow_id,'projectId',w.project_id,'hostId',w.host_id,'lifecycle',w.lifecycle,'outcome',w.outcome,
   'phase',w.phase,'displayStatus',w.lifecycle,'entityRevision',w.entity_revision::text,'dispatchPaused',w.dispatch_paused,
   'activeCount',(select count(distinct a.attempt_id) from wf_turn tr join wf_attempt a on a.attempt_id=tr.attempt_id join task_run r on r.run_id=tr.run_id where a.workflow_id=w.workflow_id and (r.state in ('RUNNING','WAITING','STOPPING') or (r.started_at is not null and r.stopped_at is null))),
   'recoveryState',w.recovery,'blockers',case when w.lifecycle='ACTIVE' and w.phase='VALIDATION' then jsonb_build_array(jsonb_build_object('kind','INDEPENDENT_QA_REQUIRED','owner','QA','scope','WORKFLOW','reference',w.workflow_id::text)) else '[]'::jsonb end,'allowedActions',
   (select jsonb_agg(jsonb_build_object('action',action,'enabled',enabled,'expectedEntityRevision',w.entity_revision::text,'reasonCode',case when enabled then null else 'STATE_CONFLICT' end) order by ordinal)
    from (select action,ordinal,w.lifecycle='ACTIVE' and (action<>'POST_MESSAGE' or (not w.dispatch_paused and not exists(select 1 from wf_attempt where workflow_id=w.workflow_id and current_turn_id is not null) and not exists(select 1 from wf_queue_slot where workflow_id=w.workflow_id and queue_state in ('QUEUED','CLAIMED')))) and (action<>'PAUSE_DISPATCH' or not w.dispatch_paused) and (action<>'RESUME_DISPATCH' or w.dispatch_paused) enabled
      from unnest(array['POST_MESSAGE','PAUSE_DISPATCH','RESUME_DISPATCH','CANCEL_WORKFLOW']) with ordinality as actions(action,ordinal)) actual)) into value
   from wf_workflow w where w.workflow_id=p_workflow and w.workflow_id=p_entity;
   if value is not null then
      value := wf_quality_workflow_value(p_workflow,value);
   end if;
 elsif p_kind='TURN' then
  select jsonb_build_object('turnId',t.turn_id,'attemptId',t.attempt_id,'runId',t.run_id,'turnPurpose',t.purpose,'entityRevision',t.entity_revision::text) into value
   from wf_turn t join wf_managed_submit_intent i on i.turn_id=t.turn_id where i.workflow_id=p_workflow and t.turn_id=p_entity;
 elsif p_kind='TASK' then
  select jsonb_build_object('taskId',t.task_id,'workflowId',t.workflow_id,'lifecycle',t.lifecycle,'outcome',t.outcome,'entityRevision',t.entity_revision::text,
   'contractRevision',t.contract_revision::text,'currentAttemptId',t.current_attempt_id,'displayStatus',t.lifecycle,'blockers','[]'::jsonb,'allowedActions','[]'::jsonb) into value
   from wf_task t join wf_task_contract_snapshot c using(task_id) where t.workflow_id=p_workflow and t.task_id=p_entity;
 elsif p_kind='ATTEMPT' then
  select jsonb_build_object('attemptId',a.attempt_id,'taskId',a.task_id,'lifecycle',a.lifecycle,'outcome',a.outcome,'entityRevision',a.entity_revision::text,
   'bindingId',a.binding_id,'bindingGeneration',a.binding_generation::text,'currentTurnId',a.current_turn_id,'superseding',false,'resultId',mr.result_id,'acceptanceReceipt',mr.acceptance_receipt) into value
   from wf_attempt a join wf_execution_context x using(attempt_id) left join wf_turn tr on tr.turn_id=a.current_turn_id left join wf_managed_result mr on mr.run_id=tr.run_id where a.workflow_id=p_workflow and a.attempt_id=p_entity;
 elsif p_kind='BINDING' then
  select jsonb_build_object('bindingId',b.binding_id,'generation',b.generation::text,'role',b.role,'profileSnapshotId',b.profile_id,
    'conversationId',c.conversation_id,'workspaceId',x.workspace_id,'executionContextId',x.execution_context_id) into value
   from wf_binding b join wf_execution_context x using(binding_id) left join conversation c on c.conversation_id=x.conversation_id
   where b.workflow_id=p_workflow and b.binding_id=p_entity;
 elsif p_kind='WORKSPACE' then
  select jsonb_build_object('workspaceId',p.workspace_id,'hostId',p.host_id,'attemptId',p.attempt_id,'executionContextId',p.execution_context_id,
   'bindingGeneration',x.binding_generation::text,'pathIdentityDigest',p.path_identity_digest,'repository',p.repository,'canonicalPath',p.canonical_path,'actualCwd',p.actual_cwd,
   'baseRevision',p.base_revision,'inputDigest',p.input_digest,'state',case when a.execution_closed then 'RELEASED' when r.started_at is not null and r.stopped_at is null and r.state='ENDED' then 'STOP_UNCONFIRMED' when r.state in ('RUNNING','WAITING','STOPPING') then 'OCCUPIED' else 'READY' end,'entityRevision',(p.record_revision+case when r.started_at is not null then 1 else 0 end+case when r.state='ENDED' then 1 else 0 end+case when a.execution_closed then 1 else 0 end)::text) into value
   from wf_workspace_preparation p join wf_execution_context x using(execution_context_id) join wf_attempt a on a.attempt_id=x.attempt_id left join wf_turn tr on tr.turn_id=a.current_turn_id left join task_run r on r.run_id=tr.run_id where p.workflow_id=p_workflow and p.workspace_id=p_entity and p.state='BOUND';
 elsif p_kind='DELIVERY' then
  select jsonb_build_object('queueItemId',q.queue_item_id,'logicalMessageId',q.logical_message_id,'messageId',q.message_id,'messageRevision',i.message_revision::text,
   'queueRevision',q.queue_revision::text,'mailboxSeq',q.mailbox_seq::text,'dispatchId',i.dispatch_id,'queueState',q.queue_state,'requestedMode',q.requested_mode,
   'actualPath',case when d.send_reserved_at is null then null else 'NEXT_TURN' end,'targetTurnId',i.turn_id,'fallbackReason',case when q.requested_mode='STEER_PREFERRED' and d.send_reserved_at is not null then 'BOUNDARY_PROFILE_USES_NEXT_TURN' else null end,
   'nativeEvidence',case when d.send_reserved_at is null or r.delivery_evidence is null then null else coalesce(r.delivery_evidence->>'kind','UNKNOWN') end,
   'businessAcceptance',case when mr.run_id is not null then 'ACCEPTED' when te.stop_consumed_at is not null then 'REJECTED' else 'PENDING' end,'acceptanceReceipt',mr.acceptance_receipt,'acceptanceMode',q.acceptance_mode,
   'evidenceRef',case when mr.run_id is null then null else 'workflow-result:'||mr.result_id::text end,'observedAt',mr.observed_at,
   'dispatchPhase',case when d.run_id is null then 'NOT_CLAIMED' when d.send_reserved_at is null then 'CLAIMED' when r.delivery_evidence is null then 'SEND_STARTED' else 'EVIDENCE_RECORDED' end,'sendStartedAt',d.send_reserved_at)
   || case when mr.run_id is null and te.stop_consumed_at is not null and c.business_rejection_reason is not null
           then jsonb_build_object('businessRejectionReason',c.business_rejection_reason) else '{}'::jsonb end into value
  from wf_managed_submit_intent i join wf_queue_slot q on q.queue_item_id=i.queue_item_id left join wf_managed_dispatch_right d on d.run_id=i.run_id
  left join task_run r on r.run_id=i.run_id left join wf_managed_result mr on mr.run_id=i.run_id left join wf_managed_terminal_effect te on te.run_id=i.run_id
  left join wf_managed_execution_closeout c on c.run_id=i.run_id where i.workflow_id=p_workflow and i.run_id=p_entity;
 end if;
 return value;
end $$;
