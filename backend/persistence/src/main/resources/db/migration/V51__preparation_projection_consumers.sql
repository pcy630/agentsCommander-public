-- V1 preparation consumer repair. V47--V50 remain byte-identical.
-- This source receipt distinguishes new checked projections from untrusted historical JSON.
create table wf_preparation_projection_fact (
 event_id uuid primary key references wf_event(event_id) on delete cascade,
 workflow_id uuid not null references wf_workflow(workflow_id),
 entity_kind text not null check(entity_kind in ('WORKFLOW','TASK','ATTEMPT','WORKSPACE','BINDING')),
 entity_id uuid not null,created_at timestamptz not null default clock_timestamp()
);
revoke all on wf_preparation_projection_fact from public;
create function wf_preparation_fact_immutable() returns trigger language plpgsql as $$ begin
 if tg_op='DELETE' and wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
 raise exception 'preparation projection source is immutable' using errcode='23514';
end $$;
create trigger wf_preparation_fact_immutable before update or delete on wf_preparation_projection_fact for each row execute function wf_preparation_fact_immutable();
-- Same current relational facts serve the narrow writer and snapshot freshness check. No caller policy.
create function wf_preparation_projection_value(p_workflow uuid,p_kind text,p_entity uuid) returns jsonb language plpgsql stable as $$
declare value jsonb;
begin
 if not exists(select 1 from wf_profile_stage where workflow_id=p_workflow) then return null;end if;
 if p_kind='WORKFLOW' then
  select jsonb_build_object('workflowId',w.workflow_id,'projectId',w.project_id,'hostId',w.host_id,'lifecycle',w.lifecycle,'outcome',w.outcome,
   'phase',w.phase,'displayStatus',w.lifecycle,'entityRevision',w.entity_revision::text,'dispatchPaused',w.dispatch_paused,
   'activeCount',(select count(distinct a.attempt_id) from wf_turn tr join wf_attempt a on a.attempt_id=tr.attempt_id join task_run r on r.run_id=tr.run_id where a.workflow_id=w.workflow_id and (r.state in ('RUNNING','WAITING','STOPPING') or (r.started_at is not null and r.stopped_at is null))),
   'recoveryState',w.recovery,'blockers','[]'::jsonb,'allowedActions',
   (select jsonb_agg(jsonb_build_object('action',action,'enabled',enabled,'expectedEntityRevision',w.entity_revision::text,'reasonCode',case when enabled then null else 'STATE_CONFLICT' end) order by ordinal)
    from (select action,ordinal,w.lifecycle='ACTIVE' and (action<>'POST_MESSAGE' or not w.dispatch_paused) and (action<>'PAUSE_DISPATCH' or not w.dispatch_paused) and (action<>'RESUME_DISPATCH' or w.dispatch_paused) enabled
      from unnest(array['POST_MESSAGE','PAUSE_DISPATCH','RESUME_DISPATCH','CANCEL_WORKFLOW']) with ordinality as actions(action,ordinal)) actual)) into value
   from wf_workflow w where w.workflow_id=p_workflow and w.workflow_id=p_entity;
 elsif p_kind='TASK' then
  select jsonb_build_object('taskId',t.task_id,'workflowId',t.workflow_id,'lifecycle',t.lifecycle,'outcome',t.outcome,'entityRevision',t.entity_revision::text,
   'contractRevision',t.contract_revision::text,'currentAttemptId',t.current_attempt_id,'displayStatus',t.lifecycle,'blockers','[]'::jsonb,'allowedActions','[]'::jsonb) into value
   from wf_task t join wf_task_contract_snapshot c using(task_id) where t.workflow_id=p_workflow and t.task_id=p_entity;
 elsif p_kind='ATTEMPT' then
  select jsonb_build_object('attemptId',a.attempt_id,'taskId',a.task_id,'lifecycle',a.lifecycle,'outcome',a.outcome,'entityRevision',a.entity_revision::text,
   'bindingId',a.binding_id,'bindingGeneration',a.binding_generation::text,'currentTurnId',a.current_turn_id,'superseding',false,'resultId',null,'acceptanceReceipt',null) into value
   from wf_attempt a join wf_execution_context x using(attempt_id) where a.workflow_id=p_workflow and a.attempt_id=p_entity;
 elsif p_kind='BINDING' then
  select jsonb_build_object('bindingId',b.binding_id,'generation',b.generation::text,'role',b.role,'profileSnapshotId',b.profile_id,
    'conversationId',c.conversation_id,'workspaceId',x.workspace_id,'executionContextId',x.execution_context_id) into value
   from wf_binding b join wf_execution_context x using(binding_id) left join conversation c on c.conversation_id=x.conversation_id
   where b.workflow_id=p_workflow and b.binding_id=p_entity;
 elsif p_kind='WORKSPACE' then
  select jsonb_build_object('workspaceId',p.workspace_id,'hostId',p.host_id,'attemptId',p.attempt_id,'executionContextId',p.execution_context_id,
   'bindingGeneration',x.binding_generation::text,'pathIdentityDigest',p.path_identity_digest,'repository',p.repository,'canonicalPath',p.canonical_path,'actualCwd',p.actual_cwd,
   'baseRevision',p.base_revision,'inputDigest',p.input_digest,'state','READY','entityRevision',p.record_revision::text) into value
   from wf_workspace_preparation p join wf_execution_context x using(execution_context_id) where p.workflow_id=p_workflow and p.workspace_id=p_entity and p.state='BOUND';
 end if;
 return value;
end $$;
create or replace function wf_append_projection_event(
 p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint,p_event uuid,
 p_occurred_at timestamptz,p_kind text,p_json jsonb,p_bytes bytea,p_sha text)
returns void language plpgsql security definer as $$
declare gate_state text;entity uuid;actual jsonb;
begin
 gate_state:=wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,p_sequence);
 if p_kind is null or p_kind not in ('PROFILE','BINDING','WORKFLOW','TASK','ATTEMPT','WORKSPACE') or (p_json is null)=(p_bytes is null) then raise exception 'projection event branch mismatch' using errcode='23514';end if;
 if p_json is not null then
  if p_sha is not null or p_json->>'type' is distinct from 'ENTITY_UPSERTED' or p_json #>> '{entity,kind}' is distinct from p_kind
   or (p_json->>'eventId')::uuid is distinct from p_event or (p_json->>'hostId')::uuid is distinct from p_host
   or (p_json->>'workflowId')::uuid is distinct from p_workflow or p_json->>'workflowSeq' is distinct from p_sequence::text or p_json->>'causationId' is not null
   or p_json->>'schemaVersion' is distinct from '1' or (p_json->>'occurredAt')::timestamptz is distinct from p_occurred_at then raise exception 'projection event scope mismatch' using errcode='23514';end if;
  entity:=case p_kind when 'WORKFLOW' then (p_json#>>'{entity,value,workflowId}')::uuid when 'TASK' then (p_json#>>'{entity,value,taskId}')::uuid when 'ATTEMPT' then (p_json#>>'{entity,value,attemptId}')::uuid when 'WORKSPACE' then (p_json#>>'{entity,value,workspaceId}')::uuid when 'BINDING' then (p_json#>>'{entity,value,bindingId}')::uuid else null end;
  actual:=wf_preparation_projection_value(p_workflow,p_kind,entity);
  if p_kind in ('WORKFLOW','TASK','ATTEMPT','WORKSPACE') and (actual is null or actual is distinct from p_json#>'{entity,value}') then raise exception 'preparation projection does not match actual aggregate' using errcode='23514';end if;
  if p_kind='BINDING' and actual is not null and actual is distinct from p_json#>'{entity,value}' then raise exception 'prepared binding context mismatch' using errcode='23514';end if;
  insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values(p_workflow,p_sequence,p_event,null,p_json,p_occurred_at);
  if actual is not null then insert into wf_preparation_projection_fact(event_id,workflow_id,entity_kind,entity_id) values(p_event,p_workflow,p_kind,entity);end if;
 else
  if p_kind<>'PROFILE' or gate_state<>'BYTES_WRITER_ENABLED' or octet_length(p_bytes)=0 or p_sha is null or p_sha !~ '^[0-9a-f]{64}$' then raise exception 'projection bytes rejected' using errcode='23514';end if;
  insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,payload_format,payload_entity_kind,event_bytes,event_bytes_sha256,created_at) values(p_workflow,p_sequence,p_event,null,'UTF8_JSON_V1','PROFILE',p_bytes,p_sha,p_occurred_at);
 end if;
end $$;
-- Only the same authorized A06 cleanup transaction may remove its pre-existing gap.
create or replace function wf_immutable_message_fact() returns trigger language plpgsql as $$ begin
 if tg_op='DELETE' and tg_table_name in ('wf_event','wf_command_inbox','wf_projection_gap') then
  if wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
 end if;
 raise exception 'immutable command, event, or message fact' using errcode='23514';
end $$;
do $pin$ declare s text:=current_schema();begin
 execute format('alter function wf_append_projection_event(uuid,bigint,text,uuid,bigint,uuid,timestamptz,text,jsonb,bytea,text) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_preparation_projection_value(uuid,text,uuid) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_preparation_fact_immutable() set search_path to pg_catalog,%I,pg_temp',s);
end $pin$;
