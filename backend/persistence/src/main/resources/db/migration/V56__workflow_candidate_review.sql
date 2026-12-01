-- Candidate bytes and their public identities are append-only. Project cleanup owns deletion.
create table wf_candidate_revision (
    workflow_id uuid not null references wf_workflow(workflow_id) on delete cascade,
    result_id uuid not null,
    revision bigint not null check (revision > 0),
    candidate jsonb not null,
    manifest jsonb not null,
    archive bytea not null,
    archive_digest text not null check (archive_digest ~ '^sha256:[0-9a-f]{64}$'),
    diff jsonb not null,
    primary key (workflow_id,result_id,revision)
);
create trigger wf_candidate_revision_no_update before update on wf_candidate_revision
    for each row execute function wf_preparation_immutable();

create table wf_quality_state (
    workflow_id uuid primary key references wf_workflow(workflow_id) on delete cascade,
    result_id uuid not null,
    candidate_revision bigint not null,
    state text not null check (state in ('FROZEN','ASSIGNED','CLAIMED','REJECTED','REWORK','MANUAL','DELIVERED')),
    human_actor_id uuid,
    foreign key (workflow_id,result_id,candidate_revision)
        references wf_candidate_revision(workflow_id,result_id,revision) on delete cascade,
    check ((state in ('REWORK','MANUAL')) = (human_actor_id is not null))
);

create table wf_qa_assignment (
    binding_id uuid primary key,
    actor_id uuid not null unique,
    workflow_id uuid not null,
    result_id uuid not null,
    candidate_revision bigint not null,
    task_id uuid not null unique,
    attempt_id uuid not null unique,
    credential_digest text not null unique check (credential_digest ~ '^sha256:[0-9a-f]{64}$'),
    environment_digest text not null check (environment_digest ~ '^sha256:[0-9a-f]{64}$'),
    expires_at timestamptz not null,
    assigned_by uuid not null,
    assigned_generation bigint not null,
    claimed_at timestamptz,
    superseded_at timestamptz,
    review jsonb,
    foreign key (workflow_id,result_id,candidate_revision)
        references wf_candidate_revision(workflow_id,result_id,revision) on delete cascade
);
create index wf_qa_assignment_candidate on wf_qa_assignment (workflow_id,result_id,candidate_revision);

revoke all on wf_candidate_revision,wf_quality_state,wf_qa_assignment from public;

alter table wf_preparation_projection_fact drop constraint wf_preparation_projection_fact_entity_kind_check;
alter table wf_preparation_projection_fact add check(entity_kind in
    ('WORKFLOW','TASK','ATTEMPT','WORKSPACE','BINDING','DELIVERY','TURN','CANDIDATE','REVIEW'));

create function wf_quality_projection_value(p_workflow uuid,p_kind text,p_entity uuid)
returns jsonb language sql stable as $$
    select case p_kind
      when 'CANDIDATE' then (select c.candidate from wf_candidate_revision c
        join wf_quality_state s using(workflow_id,result_id)
        where c.workflow_id=p_workflow and c.result_id=p_entity and c.revision=s.candidate_revision)
      when 'REVIEW' then (select a.review from wf_qa_assignment a
        where a.workflow_id=p_workflow and a.task_id=p_entity)
    end
$$;

create function wf_publish_quality_projection(p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,
    p_kind text,p_entity uuid,p_event uuid)
returns void language plpgsql security definer as $$
declare
    observed timestamptz := clock_timestamp();
    seq bigint;
    payload jsonb;
begin
    select workflow_seq into strict seq from wf_workflow where workflow_id=p_workflow for update;
    perform wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,seq);
    payload := wf_quality_projection_value(p_workflow,p_kind,p_entity);
    if payload is null then
        raise exception 'candidate or review projection source missing' using errcode='23514';
    end if;
    update wf_workflow set workflow_seq=workflow_seq+1 where workflow_id=p_workflow returning workflow_seq into seq;
    insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at)
        values(p_workflow,seq,p_event,null,jsonb_build_object('schemaVersion',1,'eventId',p_event,
        'hostId',p_host,'workflowId',p_workflow,'workflowSeq',seq::text,'causationId',null,
        'occurredAt',observed,'type','ENTITY_UPSERTED','entity',jsonb_build_object('kind',p_kind,'value',payload)),observed);
    insert into wf_preparation_projection_fact(event_id,workflow_id,entity_kind,entity_id)
        values(p_event,p_workflow,p_kind,p_entity);
end $$;

revoke all on function wf_publish_quality_projection(uuid,bigint,text,uuid,text,uuid,uuid) from public;
do $pin$ declare s text := current_schema(); begin
    execute format('alter function wf_publish_quality_projection(uuid,bigint,text,uuid,text,uuid,uuid) set search_path to pg_catalog,%I,pg_temp',s);
end $pin$;

create view wf_qa_active_credential as
    select a.credential_digest,a.actor_id as assignment_id,w.project_id,a.workflow_id,
        a.result_id,a.candidate_revision,a.expires_at
    from wf_qa_assignment a
    join wf_quality_state s using(workflow_id,result_id,candidate_revision)
    join wf_workflow w using(workflow_id)
    join wf_authorization_grant g on g.grant_id=w.grant_id and g.state='ACTIVE'
    join console_administrator admin on admin.actor_id=a.assigned_by and admin.enabled
        and admin.credential_generation=a.assigned_generation
    where a.superseded_at is null
      and a.expires_at>clock_timestamp()
      and ((w.lifecycle='ACTIVE' and s.state in ('ASSIGNED','CLAIMED','REJECTED'))
           or (w.lifecycle='ENDED' and w.outcome='COMPLETED' and s.state='DELIVERED'));
revoke all on wf_qa_active_credential from public;

-- The existing checked Workflow projection now advertises only legal quality transitions.
create function wf_quality_workflow_value(p_workflow uuid,p_previous jsonb)
returns jsonb language plpgsql stable as $$
declare
    quality text;
    lifecycle text := p_previous->>'lifecycle';
    recovery text := p_previous->>'recoveryState';
    revision text := p_previous->>'entityRevision';
    actions jsonb;
    has_result boolean;
    grant_active boolean;
    expired_assignment boolean;
begin
    select state into quality from wf_quality_state where workflow_id=p_workflow;
    select exists(select 1 from wf_managed_submit_intent i join wf_managed_result r using(run_id)
      join wf_task t on t.task_id=i.task_id and t.current_attempt_id=i.attempt_id
      join wf_attempt a on a.attempt_id=i.attempt_id
      join wf_managed_terminal_effect e using(run_id)
      where i.workflow_id=p_workflow and t.lifecycle='REVIEW_PENDING'
        and a.lifecycle='ENDED' and a.execution_closed and e.stop_consumed_at is not null)
    into has_result;
    if quality is null and not has_result then
        return p_previous;
    end if;
    select exists (select 1 from wf_workflow w join wf_authorization_grant g using(grant_id)
        where w.workflow_id=p_workflow and g.state='ACTIVE') into grant_active;
    select exists(select 1 from wf_qa_assignment where workflow_id=p_workflow and superseded_at is null
        and expires_at<=statement_timestamp() and review is null) into expired_assignment;
    select jsonb_agg(jsonb_build_object('action',action,'enabled',true,'expectedEntityRevision',revision,'reasonCode',null)
        order by ordinal) into actions
    from (values
        (1,'REPORT_RESULT',quality is null and has_result and lifecycle='ACTIVE' and recovery='NONE' and grant_active),
        (2,'READ_CANDIDATE',quality is not null),
        (3,'ASSIGN_QA',lifecycle='ACTIVE' and recovery='NONE' and grant_active
            and (quality='FROZEN' or (quality in ('ASSIGNED','CLAIMED') and expired_assignment))),
        (4,'REQUEST_REWORK',lifecycle='ACTIVE' and recovery='NONE' and grant_active and quality='REJECTED'
            and not exists (select 1 from wf_task t join wf_task_contract_snapshot tc using(task_id)
                join wf_defect_lineage d on d.goal_id=t.goal_id and
                    (d.defect_id=t.defect_id or d.fingerprint='quality-repair:'||tc.requirement_set_id::text)
                where t.workflow_id=p_workflow and d.automatic_rework_used>=2)),
        (5,'TAKE_OVER',lifecycle='ACTIVE' and grant_active and quality in ('FROZEN','ASSIGNED','CLAIMED','REJECTED')),
        (6,'RETURN_CONTROL',lifecycle='ACTIVE' and grant_active and quality in ('REWORK','MANUAL'))
    ) action_list(ordinal,action,enabled) where enabled;
    if quality is not null then
        p_previous:=jsonb_set(p_previous,'{displayStatus}',to_jsonb(quality));
    end if;
    return jsonb_set(p_previous,'{allowedActions}',(p_previous->'allowedActions')||coalesce(actions,'[]'::jsonb));
end $$;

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
   'dispatchPhase',case when d.run_id is null then 'NOT_CLAIMED' when d.send_reserved_at is null then 'CLAIMED' when r.delivery_evidence is null then 'SEND_STARTED' else 'EVIDENCE_RECORDED' end,'sendStartedAt',d.send_reserved_at) into value
  from wf_managed_submit_intent i join wf_queue_slot q on q.queue_item_id=i.queue_item_id left join wf_managed_dispatch_right d on d.run_id=i.run_id
  left join task_run r on r.run_id=i.run_id left join wf_managed_result mr on mr.run_id=i.run_id left join wf_managed_terminal_effect te on te.run_id=i.run_id where i.workflow_id=p_workflow and i.run_id=p_entity;
 end if;
 return value;
end $$;
