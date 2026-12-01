-- Forward only. Stable T1 identity commits before RunJournal's independent admission.
create table wf_managed_conversation (
 conversation_id uuid primary key references conversation(conversation_id),
 execution_context_id uuid not null unique references wf_execution_context(execution_context_id),
 project_id uuid not null,workflow_id uuid not null,binding_id uuid not null,binding_generation bigint not null,
 created_at timestamptz not null default clock_timestamp()
);
create table wf_managed_submit_intent (
 run_id uuid primary key,dispatch_id uuid not null unique default gen_random_uuid(),turn_id uuid not null unique references wf_turn(turn_id),
 queue_item_id uuid not null unique references wf_queue_slot(queue_item_id),
 execution_context_id uuid not null references wf_execution_context(execution_context_id),
 project_id uuid not null,workflow_id uuid not null,task_id uuid not null,attempt_id uuid not null,
 conversation_id uuid not null,binding_id uuid not null,binding_generation bigint not null,
 contract_revision bigint not null,message_id uuid not null,message_revision bigint not null,
 body_digest text not null,input_digest text not null,environment_digest text not null,
 profile_id uuid not null,profile_key bytea not null,key_sha256 text not null,probe_id uuid not null,assessment_id uuid not null,
 observation_sha256 text not null,review_sha256 text not null,
 prompt text not null,selection jsonb not null,assignment jsonb not null,assignment_digest text not null,
 created_txid bigint not null default txid_current(),created_at timestamptz not null default clock_timestamp()
);
create function wf_managed_snapshot_immutable() returns trigger language plpgsql as $$ declare wid uuid;begin
 if tg_op='DELETE' then
  if tg_table_name in ('wf_managed_conversation','wf_managed_submit_intent') then wid:=old.workflow_id;else select workflow_id into wid from wf_managed_submit_intent where run_id=old.run_id;end if;
  if wid is not null and wf_preparation_cleanup_marked(wid) then return old;end if;
 end if;raise exception 'managed snapshot is immutable' using errcode='23514';end $$;
create trigger wf_managed_conversation_immutable before update or delete on wf_managed_conversation for each row execute function wf_managed_snapshot_immutable();
create trigger wf_managed_submit_intent_immutable before update or delete on wf_managed_submit_intent for each row execute function wf_managed_snapshot_immutable();
create table wf_managed_execution_fence (
 execution_context_id uuid primary key references wf_execution_context(execution_context_id),
 generation bigint not null default 1 check(generation>0),paused boolean not null default false,invalidated_at timestamptz,reason text
);
create table wf_managed_dispatch_right (
 run_id uuid primary key references wf_managed_submit_intent(run_id),
 claim_token uuid not null unique,claim_owner uuid not null,claim_txid bigint not null,
 claimed_at timestamptz not null default clock_timestamp(),dispatch_owned_at timestamptz,
 launch_reserved_at timestamptz,send_reserved_at timestamptz,revoked_at timestamptz,
 check(send_reserved_at is null or launch_reserved_at is not null),
 check(launch_reserved_at is null or dispatch_owned_at is not null)
);
create function wf_managed_dispatch_monotonic() returns trigger language plpgsql as $$ begin
 if row(new.run_id,new.claim_token,new.claim_owner,new.claim_txid,new.claimed_at) is distinct from row(old.run_id,old.claim_token,old.claim_owner,old.claim_txid,old.claimed_at)
 or (old.dispatch_owned_at is not null and new.dispatch_owned_at is distinct from old.dispatch_owned_at)
 or (old.launch_reserved_at is not null and new.launch_reserved_at is distinct from old.launch_reserved_at)
 or (old.send_reserved_at is not null and new.send_reserved_at is distinct from old.send_reserved_at)
 or (old.revoked_at is not null and new.revoked_at is distinct from old.revoked_at) then
 raise exception 'managed once rights cannot be reset' using errcode='23514';end if;return new;
end $$;
create trigger wf_managed_dispatch_monotonic before update on wf_managed_dispatch_right for each row execute function wf_managed_dispatch_monotonic();
create function wf_managed_admission_valid(p_run uuid) returns boolean language sql stable as $$
 select exists(select 1 from wf_managed_submit_intent i
 join wf_turn tr on tr.turn_id=i.turn_id and tr.run_id=i.run_id and tr.attempt_id=i.attempt_id
 join wf_run_identity ri on ri.run_id=i.run_id and ri.identity_kind='MANAGED' and ri.created_txid<>txid_current()
 join wf_execution_context x on x.execution_context_id=i.execution_context_id
 join wf_managed_conversation c on c.conversation_id=i.conversation_id and c.execution_context_id=x.execution_context_id
 join wf_claim_reservation r on r.run_id=i.run_id and r.state='PENDING'
 join wf_managed_execution_fence f on f.execution_context_id=x.execution_context_id and f.invalidated_at is null
 where i.run_id=p_run and i.created_txid<>txid_current()
 and row(i.project_id,i.workflow_id,i.task_id,i.attempt_id,i.conversation_id,i.binding_id,i.binding_generation,i.profile_id,i.profile_key,i.key_sha256,i.probe_id,i.assessment_id,i.observation_sha256,i.review_sha256)
 is not distinct from row(x.project_id,x.workflow_id,x.task_id,x.attempt_id,x.conversation_id,x.binding_id,x.binding_generation,x.profile_id,x.profile_key,x.key_sha256,x.probe_id,x.assessment_id,x.observation_sha256,x.review_sha256)
 and row(r.project_id,r.conversation_id,r.workflow_id,r.task_id,r.attempt_id,r.turn_id,r.binding_id,r.binding_generation,r.contract_revision)
 is not distinct from row(i.project_id,i.conversation_id,i.workflow_id,i.task_id,i.attempt_id,i.turn_id,i.binding_id,i.binding_generation,i.contract_revision))
$$;
-- Terminal publication is lightweight and never locks a workflow from a native run transaction.
create table wf_managed_terminal_effect (
 run_id uuid primary key,terminal_revision bigint not null,created_at timestamptz not null default clock_timestamp(),
 consumed_at timestamptz,stop_consumed_at timestamptz
);
create function wf_managed_terminal_publish() returns trigger language plpgsql as $$ begin
 if new.state='ENDED' and old.state<>'ENDED' and exists(select 1 from wf_managed_submit_intent where run_id=new.run_id) then
 insert into wf_managed_terminal_effect(run_id,terminal_revision) values(new.run_id,new.revision) on conflict do nothing;
 end if;return new;
end $$;
create trigger wf_managed_terminal_publish after update on task_run for each row execute function wf_managed_terminal_publish();
create table wf_managed_result (
 run_id uuid primary key references wf_managed_submit_intent(run_id),result_id uuid not null unique,
 manifest jsonb not null,manifest_digest text not null,artifact_manifest jsonb not null,
 source_revision text not null,input_digest text not null,environment_digest text not null,
 acceptance_receipt jsonb not null,observed_at timestamptz not null default clock_timestamp()
);
create trigger wf_managed_result_immutable before update or delete on wf_managed_result for each row execute function wf_managed_snapshot_immutable();
create table wf_managed_control_application (
 effect_id uuid primary key,workflow_id uuid not null,control_seq bigint not null,command_type text not null,
 applied_at timestamptz not null default clock_timestamp()
);
create table wf_managed_stop_effect (
 run_id uuid primary key,project_id uuid not null,reason text not null,created_at timestamptz not null default clock_timestamp(),completed_at timestamptz
);
create table wf_workspace_cleanup (
 cleanup_id uuid primary key,project_id uuid not null,workspace_id uuid not null unique,
 repository text not null,canonical_path text not null,physical_observation jsonb not null,final_input_digest text not null,artifact_manifests jsonb not null default '{}'::jsonb,
 state text not null default 'PENDING' check(state in ('PENDING','COMPLETE')),created_at timestamptz not null default clock_timestamp(),completed_at timestamptz
);
create function wf_managed_marker(p_run uuid,p_action text) returns void language sql as $$
 select pg_advisory_xact_lock(hashtextextended('wf-managed:'||p_action||':'||p_run::text,51))
$$;
create function wf_managed_marked(p_run uuid,p_action text) returns boolean language sql stable as $$
 select exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted and objsubid=1
 and classid=((hashtextextended('wf-managed:'||p_action||':'||p_run::text,51)>>32)&4294967295)::oid
 and objid=(hashtextextended('wf-managed:'||p_action||':'||p_run::text,51)&4294967295)::oid)
$$;
create function wf_managed_session(p_run uuid,p_token uuid,p_owner uuid,p_ref jsonb) returns boolean language plpgsql as $$
declare r task_run;d wf_managed_dispatch_right;
begin
 select * into strict r from task_run where run_id=p_run for update;
 select * into strict d from wf_managed_dispatch_right where run_id=p_run for update;
 if row(d.claim_token,d.claim_owner) is distinct from row(p_token,p_owner) or d.revoked_at is not null
 or d.launch_reserved_at is null or d.send_reserved_at is not null or r.state<>'RUNNING' or r.stop_requested_at is not null or r.stopped_at is not null
 or jsonb_typeof(p_ref) is distinct from 'string' or length(p_ref#>>'{}') not between 1 and 400 then return false;end if;
 if r.native_session_ref is not null then return r.native_session_ref=p_ref;end if;
 perform 1 from conversation where conversation_id=r.conversation_id and project_id=r.project_id and deleted_at is null for update;
 if not found then return false;end if;
 perform wf_managed_marker(p_run,'SESSION');
 update task_run set native_session_ref=p_ref where run_id=p_run;
 update conversation set native_session_ref=p_ref,updated_at=clock_timestamp() where conversation_id=r.conversation_id;
 return true;
end $$;
create function wf_managed_decision(p_run uuid,p_token uuid,p_owner uuid,p_resume boolean) returns boolean language plpgsql as $$
declare r task_run;d wf_managed_dispatch_right;
begin
 select * into strict r from task_run where run_id=p_run for update;
 select * into strict d from wf_managed_dispatch_right where run_id=p_run for update;
 if row(d.claim_token,d.claim_owner) is distinct from row(p_token,p_owner) or d.send_reserved_at is null or d.revoked_at is not null
 or r.state not in ('RUNNING','WAITING') or r.stop_requested_at is not null or r.stopped_at is not null then return false;end if;
 if p_resume then
  if exists(select 1 from decision where run_id=p_run and delivery_state in ('QUEUED','SENDING')) or not exists(select 1 from decision where run_id=p_run and delivery_state='DELIVERED') then return false;end if;
  perform wf_managed_marker(p_run,'RESUME');update task_run set state='RUNNING' where run_id=p_run;
 else
  if not exists(select 1 from decision where run_id=p_run and delivery_state in ('QUEUED','SENDING')) then return false;end if;
  perform wf_managed_marker(p_run,'WAIT');update task_run set state='WAITING' where run_id=p_run;
 end if;return true;
end $$;
create function wf_managed_request_fence() returns trigger language plpgsql as $$ begin
 if exists(select 1 from wf_managed_submit_intent where run_id=old.run_id) then
  if old.started_at is null and new.started_at is not null and not exists(select 1 from wf_managed_dispatch_right where run_id=new.run_id and claim_txid=txid_current()) then raise exception 'managed first start requires owning atomic claim' using errcode='23514';end if;
  if (to_jsonb(new)-array['state','end_reason','native_outcome','delivery_evidence','native_session_ref','revision','output_truncated','output_eof_state','output_dropped_frames','output_complete','started_at','stop_requested_at','stopped_at','ended_at','applied_selection'])
   is distinct from (to_jsonb(old)-array['state','end_reason','native_outcome','delivery_evidence','native_session_ref','revision','output_truncated','output_eof_state','output_dropped_frames','output_complete','started_at','stop_requested_at','stopped_at','ended_at','applied_selection']) then raise exception 'managed original request is immutable' using errcode='23514';end if;
  if new.native_session_ref is distinct from old.native_session_ref and not wf_managed_marked(old.run_id,'SESSION') then raise exception 'managed session requires owning handle' using errcode='23514';end if;
  if old.state='RUNNING' and new.state='WAITING' and not wf_managed_marked(old.run_id,'WAIT') then raise exception 'managed wait requires owning handle' using errcode='23514';end if;
  if old.state='WAITING' and new.state='RUNNING' and not wf_managed_marked(old.run_id,'RESUME') then raise exception 'managed resume requires owning handle' using errcode='23514';end if;
 end if;return new;
end $$;
create trigger wf_managed_request_fence before update on task_run for each row execute function wf_managed_request_fence();
create function wf_managed_invalidate(p_workflow uuid,p_reason text) returns void language plpgsql as $$ begin
 lock table task_run in exclusive mode;
 update wf_managed_execution_fence f set invalidated_at=coalesce(f.invalidated_at,clock_timestamp()),reason=coalesce(f.reason,p_reason),generation=generation+1
 from wf_execution_context x where x.workflow_id=p_workflow and x.execution_context_id=f.execution_context_id;
 update wf_claim_reservation set state='REVOKED' where workflow_id=p_workflow and state in ('PENDING','RESERVED');
 update wf_managed_dispatch_right d set revoked_at=coalesce(d.revoked_at,clock_timestamp()) from wf_managed_submit_intent i where i.workflow_id=p_workflow and i.run_id=d.run_id;
 insert into wf_managed_stop_effect(run_id,project_id,reason) select run_id,project_id,p_reason from wf_managed_submit_intent where workflow_id=p_workflow on conflict do nothing;
end $$;
create function wf_managed_workflow_fence() returns trigger language plpgsql as $$ begin
 if new.dispatch_paused is distinct from old.dispatch_paused then
  lock table task_run in exclusive mode;
  update wf_managed_execution_fence f set paused=new.dispatch_paused from wf_execution_context x where x.workflow_id=new.workflow_id and f.execution_context_id=x.execution_context_id;
 end if;
 if (old.lifecycle='ACTIVE' and new.lifecycle<>'ACTIVE') or new.recovery is distinct from old.recovery then perform wf_managed_invalidate(new.workflow_id,'WORKFLOW_STATE_CHANGED');end if;
 return new;
end $$;
create trigger wf_managed_workflow_fence after update on wf_workflow for each row execute function wf_managed_workflow_fence();
create function wf_managed_binding_fence() returns trigger language plpgsql as $$ begin
 if new.generation is distinct from old.generation or (old.active and not new.active) then perform wf_managed_invalidate(new.workflow_id,'BINDING_CHANGED');end if;return new;
end $$;
create trigger wf_managed_binding_fence after update on wf_binding for each row execute function wf_managed_binding_fence();
create function wf_managed_grant_fence() returns trigger language plpgsql as $$ declare wid uuid;begin
 if new.state='REVOKED' and old.state<>'REVOKED' then
  for wid in select workflow_id from wf_workflow where grant_id=new.grant_id order by workflow_id loop perform wf_managed_invalidate(wid,'GRANT_REVOKED');end loop;
 end if;return new;
end $$;
create trigger wf_managed_grant_fence after update on wf_authorization_grant for each row execute function wf_managed_grant_fence();

create table wf_managed_execution_closeout(run_id uuid primary key,final_input_digest text not null,closed_at timestamptz not null default clock_timestamp());
create table wf_managed_abandoned_intent(run_id uuid primary key,abandoned_at timestamptz not null default clock_timestamp());
alter table wf_preparation_projection_fact drop constraint wf_preparation_projection_fact_entity_kind_check;
alter table wf_preparation_projection_fact add check(entity_kind in ('WORKFLOW','TASK','ATTEMPT','WORKSPACE','BINDING','DELIVERY','TURN'));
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
create or replace function wf_append_projection_event(
 p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint,p_event uuid,
 p_occurred_at timestamptz,p_kind text,p_json jsonb,p_bytes bytea,p_sha text)
returns void language plpgsql security definer as $$
declare gate_state text;entity uuid;actual jsonb;
begin
 gate_state:=wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,p_sequence);
 if p_kind is null or p_kind not in ('PROFILE','BINDING','WORKFLOW','TASK','ATTEMPT','WORKSPACE','DELIVERY','TURN') or (p_json is null)=(p_bytes is null) then raise exception 'projection event branch mismatch' using errcode='23514';end if;
 if p_json is not null then
  if p_sha is not null or p_json->>'type' is distinct from 'ENTITY_UPSERTED' or p_json #>> '{entity,kind}' is distinct from p_kind
   or (p_json->>'eventId')::uuid is distinct from p_event or (p_json->>'hostId')::uuid is distinct from p_host
   or (p_json->>'workflowId')::uuid is distinct from p_workflow or p_json->>'workflowSeq' is distinct from p_sequence::text or p_json->>'causationId' is not null
   or p_json->>'schemaVersion' is distinct from '1' or (p_json->>'occurredAt')::timestamptz is distinct from p_occurred_at then raise exception 'projection event scope mismatch' using errcode='23514';end if;
  entity:=case p_kind when 'WORKFLOW' then (p_json#>>'{entity,value,workflowId}')::uuid when 'TASK' then (p_json#>>'{entity,value,taskId}')::uuid when 'ATTEMPT' then (p_json#>>'{entity,value,attemptId}')::uuid when 'TURN' then (p_json#>>'{entity,value,turnId}')::uuid when 'WORKSPACE' then (p_json#>>'{entity,value,workspaceId}')::uuid when 'BINDING' then (p_json#>>'{entity,value,bindingId}')::uuid when 'DELIVERY' then (select run_id from wf_managed_submit_intent where workflow_id=p_workflow and queue_item_id=(p_json#>>'{entity,value,queueItemId}')::uuid) else null end;
  actual:=wf_preparation_projection_value(p_workflow,p_kind,entity);
  if p_kind in ('WORKFLOW','TASK','ATTEMPT','WORKSPACE','DELIVERY','TURN') and (actual is null or actual is distinct from p_json#>'{entity,value}') then raise exception 'preparation projection does not match actual aggregate' using errcode='23514';end if;
  if p_kind='BINDING' and actual is not null and actual is distinct from p_json#>'{entity,value}' then raise exception 'prepared binding context mismatch' using errcode='23514';end if;
  insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values(p_workflow,p_sequence,p_event,null,p_json,p_occurred_at);
  if actual is not null then insert into wf_preparation_projection_fact(event_id,workflow_id,entity_kind,entity_id) values(p_event,p_workflow,p_kind,entity);end if;
 else
  if p_kind<>'PROFILE' or gate_state<>'BYTES_WRITER_ENABLED' or octet_length(p_bytes)=0 or p_sha is null or p_sha !~ '^[0-9a-f]{64}$' then raise exception 'projection bytes rejected' using errcode='23514';end if;
  insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,payload_format,payload_entity_kind,event_bytes,event_bytes_sha256,created_at) values(p_workflow,p_sequence,p_event,null,'UTF8_JSON_V1','PROFILE',p_bytes,p_sha,p_occurred_at);
 end if;
end $$;

create or replace function wf_claim_resource_no_unproven_release() returns trigger language plpgsql as $$ begin
 if tg_op='DELETE' then if old.holder_run_id is not null then raise exception 'held resource requires stop-proof release' using errcode='23514';end if;return old;end if;
 if new.resource_key<>old.resource_key then raise exception 'resource identity cannot change' using errcode='23514';end if;
 if old.holder_run_id is not null and row(new.holder_run_id,new.holder_project_id) is distinct from row(old.holder_run_id,old.holder_project_id) then
  if new.holder_run_id is not null or not exists(select 1 from task_run r join wf_managed_submit_intent i using(run_id) where r.run_id=old.holder_run_id and r.project_id=old.holder_project_id and r.state='ENDED' and (r.started_at is null or r.stopped_at is not null)) then raise exception 'held resource requires stop-proof release' using errcode='23514';end if;
 end if;return new;
end $$;

create function wf_managed_conversation_fence() returns trigger language plpgsql as $$ begin
 if exists(select 1 from wf_managed_conversation where conversation_id=old.conversation_id) then
  if row(new.project_id,new.provider_id,new.model_id,new.thought_level,new.execution_state,new.execution_revision,new.recovery_config,new.deleted_at,new.archived,new.title,new.title_source)
   is distinct from row(old.project_id,old.provider_id,old.model_id,old.thought_level,old.execution_state,old.execution_revision,old.recovery_config,old.deleted_at,old.archived,old.title,old.title_source) then raise exception 'managed conversation requires workflow governance' using errcode='23514';end if;
  if new.native_session_ref is distinct from old.native_session_ref and not exists(select 1 from wf_managed_submit_intent where conversation_id=old.conversation_id and wf_managed_marked(run_id,'SESSION')) then raise exception 'managed conversation session requires owner' using errcode='23514';end if;
 end if;return new;
end $$;
create trigger wf_managed_conversation_fence before update on conversation for each row execute function wf_managed_conversation_fence();
create or replace function wf_claim_reservation_no_reopen() returns trigger language plpgsql as $$ begin
 if tg_op='DELETE' then
  if wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
  raise exception 'claim reservations require audited cleanup' using errcode='23514';
 end if;
 if new.run_id<>old.run_id or new.project_id<>old.project_id or new.conversation_id<>old.conversation_id or new.workflow_id<>old.workflow_id or new.task_id<>old.task_id or new.attempt_id<>old.attempt_id or new.turn_id<>old.turn_id or new.binding_id<>old.binding_id or new.binding_generation<>old.binding_generation or new.contract_revision<>old.contract_revision or new.expires_at<>old.expires_at or new.fence_generation<old.fence_generation or new.fence_contract_revision<old.fence_contract_revision or old.state in ('REVOKED','CONSUMED') or (old.state='RESERVED' and new.state='PENDING') then raise exception 'claim reservation identity or terminal state cannot be reset' using errcode='23514';end if;return new;
end $$;
create or replace function wf_claim_resource_set_pending() returns trigger language plpgsql as $$ declare rid uuid;state text;wid uuid;begin
 if tg_op='UPDATE' then raise exception 'resource identity is immutable' using errcode='23514';end if;
 if tg_op='DELETE' then rid:=old.run_id;else rid:=new.run_id;end if;
 select r.state,r.workflow_id into state,wid from wf_claim_reservation r where r.run_id=rid for update;
 if tg_op='DELETE' and wf_preparation_cleanup_marked(wid) then return old;end if;
 if state is distinct from 'PENDING' then raise exception 'resource set requires pending reservation' using errcode='23514';end if;
 if tg_op='DELETE' then return old;else return new;end if;
end $$;
create or replace function wf_immutable_message_fact() returns trigger language plpgsql as $$ declare wid uuid;begin
 if tg_op='DELETE' then
  if tg_table_name in ('wf_event','wf_command_inbox','wf_projection_gap','wf_logical_message','wf_queue_withdrawal','wf_control_event') then wid:=old.workflow_id;
  elsif tg_table_name='wf_message_version' then select workflow_id into wid from wf_logical_message where logical_message_id=old.logical_message_id;end if;
  if wid is not null and wf_preparation_cleanup_marked(wid) then return old;end if;
 end if;
 raise exception 'immutable command, event, or message fact' using errcode='23514';
end $$;
create or replace function wf_delete_prepared_workflows(p_project uuid) returns void language plpgsql as $$
declare wid uuid;
begin
 if not exists(select 1 from wf_workflow where project_id=p_project) then return;end if;
 if not exists(select 1 from pg_locks where pid=pg_backend_pid() and granted and relation='task_run'::regclass and mode in ('ShareRowExclusiveLock','ExclusiveLock','AccessExclusiveLock'))
 or not exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted and mode='ExclusiveLock' and objsubid=1
 and classid=((hashtextextended('conversation-lifecycle:'||p_project::text,0)>>32)&4294967295)::oid and objid=(hashtextextended('conversation-lifecycle:'||p_project::text,0)&4294967295)::oid) then raise exception 'A06 cleanup requires actual lifecycle and claim locks' using errcode='23514';end if;
 if exists(select 1 from task_run where project_id=p_project and (state<>'ENDED' or (started_at is not null and stopped_at is null)))
 or exists(select 1 from wf_turn tr join wf_attempt a using(attempt_id) join wf_workflow w on w.workflow_id=a.workflow_id left join task_run r using(run_id) where w.project_id=p_project and r.run_id is null and not exists(select 1 from wf_managed_abandoned_intent where run_id=tr.run_id))
 or exists(select 1 from wf_claim_resource where holder_project_id=p_project)
 or exists(select 1 from wf_managed_submit_intent i join task_run r using(run_id) where i.project_id=p_project and not exists(select 1 from wf_managed_execution_closeout c join wf_managed_terminal_effect e using(run_id) where c.run_id=i.run_id and e.stop_consumed_at is not null))
 or exists(select 1 from wf_claim_reservation q where q.project_id=p_project and q.state='CONSUMED' and not exists(select 1 from task_run r where r.run_id=q.run_id and r.state='ENDED' and (r.started_at is null or r.stopped_at is not null)))
 or exists(select 1 from wf_profile_qualification_probe p where p.project_id=p_project and (p.phase<>'COMPLETE' or (p.stop_status='UNKNOWN' and not exists(select 1 from wf_profile_qualification_stop s where s.probe_id=p.probe_id)))) then raise exception 'A06 requires terminal, real stop, resource release and physical closeout' using errcode='23514';end if;
 for wid in select workflow_id from wf_workflow where project_id=p_project order by workflow_id loop perform pg_advisory_xact_lock(hashtextextended('wf-preparation-cleanup:'||wid::text,49));end loop;
 insert into wf_workspace_cleanup(cleanup_id,project_id,workspace_id,repository,canonical_path,physical_observation,final_input_digest,artifact_manifests)
 select gen_random_uuid(),p.project_id,p.workspace_id,p.repository,p.canonical_path,p.physical_observation,
 coalesce((select c.final_input_digest from wf_managed_execution_closeout c join wf_managed_submit_intent i using(run_id) where i.execution_context_id=p.execution_context_id order by c.closed_at desc limit 1),p.input_digest),
 coalesce((select jsonb_object_agg(i.run_id::text,coalesce(m.artifact_manifest,'[]'::jsonb)) from wf_managed_submit_intent i left join wf_managed_result m using(run_id) where i.execution_context_id=p.execution_context_id),'{}'::jsonb)
 from wf_workspace_preparation p where p.project_id=p_project on conflict(workspace_id) do nothing;
 delete from wf_claim_reservation_resource where run_id in (select run_id from wf_claim_reservation where project_id=p_project);
 delete from wf_claim_resource where holder_run_id is null and resource_key in (select 'workspace:'||workspace_id::text from wf_workspace_preparation where project_id=p_project union select 'binding:'||binding_id::text from wf_binding where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_claim_reservation where project_id=p_project;
 delete from wf_managed_dispatch_right where run_id in(select run_id from wf_managed_submit_intent where project_id=p_project);
 delete from wf_managed_result where run_id in(select run_id from wf_managed_submit_intent where project_id=p_project);
 delete from wf_managed_terminal_effect where run_id in(select run_id from wf_managed_submit_intent where project_id=p_project);
 delete from wf_managed_execution_closeout where run_id in(select run_id from wf_managed_submit_intent where project_id=p_project);
 delete from wf_managed_abandoned_intent where run_id in(select run_id from wf_managed_submit_intent where project_id=p_project);
 delete from wf_managed_stop_effect where project_id=p_project;
 delete from wf_managed_submit_intent where project_id=p_project;
 delete from wf_managed_conversation where project_id=p_project;
 delete from wf_queue_withdrawal where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_queue_slot where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_message_version where logical_message_id in(select logical_message_id from wf_logical_message where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_logical_message where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_mailbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_turn where attempt_id in(select attempt_id from wf_attempt where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_managed_execution_fence where execution_context_id in(select execution_context_id from wf_execution_context where project_id=p_project);
 delete from wf_execution_context where project_id=p_project;
 delete from wf_profile_qualification_probe where project_id=p_project;
 delete from wf_profile_workspace_candidate where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_workspace_preparation where project_id=p_project;
 delete from wf_task_contract_snapshot where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_attempt where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_task where project_id=p_project;
 delete from wf_binding where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_profile_stage where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_profile_snapshot where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_acceptance_requirement_set where project_id=p_project;
 delete from wf_managed_control_application where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_control_consumer_inbox where effect_id in(select effect_id from wf_control_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_control_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_control_event where project_id=p_project;
 delete from wf_consumer_inbox where effect_id in(select effect_id from wf_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_projection_gap where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_event where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_command_inbox where project_id=p_project;
 delete from wf_workflow where project_id=p_project;
 delete from wf_defect_lineage where project_id=p_project;delete from wf_budget_scope where project_id=p_project;delete from wf_authorization_grant where project_id=p_project;delete from wf_goal_lineage where project_id=p_project;
end $$;
do $pin$ declare s text:=current_schema();begin
 execute format('alter function wf_delete_prepared_workflows(uuid) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_append_projection_event(uuid,bigint,text,uuid,bigint,uuid,timestamptz,text,jsonb,bytea,text) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_preparation_projection_value(uuid,text,uuid) set search_path to pg_catalog,%I,pg_temp',s);
end $pin$;

create function wf_managed_fence_monotonic() returns trigger language plpgsql as $$ begin
 if new.execution_context_id<>old.execution_context_id or new.generation<old.generation or (old.invalidated_at is not null and new.invalidated_at is distinct from old.invalidated_at) or (old.reason is not null and new.reason is distinct from old.reason)
 or new.paused is distinct from (select w.dispatch_paused from wf_workflow w join wf_execution_context x using(workflow_id) where x.execution_context_id=new.execution_context_id) then raise exception 'managed fence cannot be reset or detached from workflow' using errcode='23514';end if;return new;
end $$;
create trigger wf_managed_fence_monotonic before update on wf_managed_execution_fence for each row execute function wf_managed_fence_monotonic();
create trigger wf_managed_control_application_immutable before update or delete on wf_managed_control_application for each row execute function wf_preparation_fact_immutable();
alter table wf_managed_control_application add foreign key(effect_id) references wf_control_outbox(effect_id);
create trigger wf_managed_closeout_immutable before update or delete on wf_managed_execution_closeout for each row execute function wf_managed_snapshot_immutable();
create trigger wf_managed_abandoned_immutable before update or delete on wf_managed_abandoned_intent for each row execute function wf_managed_snapshot_immutable();
revoke all on function wf_managed_marker(uuid,text) from public;
do $private$ declare s text:=current_schema();begin
 execute format('alter function wf_managed_session(uuid,uuid,uuid,jsonb) security definer set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_managed_decision(uuid,uuid,uuid,boolean) security definer set search_path to pg_catalog,%I,pg_temp',s);
 execute format('revoke all on function wf_managed_session(uuid,uuid,uuid,jsonb) from public');
 execute format('revoke all on function wf_managed_decision(uuid,uuid,uuid,boolean) from public');
end $private$;

create trigger wf_managed_dispatch_delete before delete on wf_managed_dispatch_right for each row execute function wf_managed_snapshot_immutable();
create function wf_managed_terminal_monotonic() returns trigger language plpgsql as $$ begin
 if tg_op='DELETE' then
  if exists(select 1 from wf_managed_submit_intent i where i.run_id=old.run_id and wf_preparation_cleanup_marked(i.workflow_id)) then return old;end if;raise exception 'terminal effect requires A06 cleanup' using errcode='23514';
 end if;
 if row(new.run_id,new.terminal_revision,new.created_at) is distinct from row(old.run_id,old.terminal_revision,old.created_at) or (old.consumed_at is not null and new.consumed_at is distinct from old.consumed_at) or (old.stop_consumed_at is not null and new.stop_consumed_at is distinct from old.stop_consumed_at) then raise exception 'terminal consumption cannot be reset' using errcode='23514';end if;return new;
end $$;
create trigger wf_managed_terminal_monotonic before update or delete on wf_managed_terminal_effect for each row execute function wf_managed_terminal_monotonic();
