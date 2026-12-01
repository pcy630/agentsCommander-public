-- Forward only. No ordinary text widening, identity/source rewrite, or new attempt.
create function wf_managed_large_input_bound(p_run uuid,p_project uuid,p_conversation uuid,p_text text,p_selection jsonb,p_key text,p_unit text)
returns boolean language sql stable as $$
 select octet_length(p_text)<=4194304 and exists(
  select 1 from wf_managed_submit_intent i
  join wf_turn t on t.turn_id=i.turn_id and t.run_id=i.run_id and t.attempt_id=i.attempt_id
  join wf_run_identity ri on ri.run_id=i.run_id and ri.identity_kind='MANAGED' and ri.created_txid<>txid_current()
  join wf_managed_conversation c on c.conversation_id=i.conversation_id and c.execution_context_id=i.execution_context_id
  where i.run_id=p_run and i.created_txid<>txid_current()
  and row(i.project_id,i.conversation_id,i.prompt,i.selection) is not distinct from row(p_project,p_conversation,p_text,p_selection)
  and p_key='workflow-run:'||p_run::text and p_unit='agentsmaster-'||p_run::text)
$$;
alter table task_run drop constraint task_run_user_text_present;
alter table task_run add constraint task_run_user_text_present check(
 user_text is not null and (length(user_text)<=65536 or
 wf_managed_large_input_bound(run_id,project_id,conversation_id,user_text,frozen_selection,idempotency_key,unit_name)));

create table wf_managed_reservation_renewal(
 renewal_id uuid primary key,run_id uuid not null references wf_managed_submit_intent(run_id) on delete cascade,
 workflow_id uuid not null,renewal_sequence bigint not null check(renewal_sequence>0),
 prior_expires_at timestamptz not null,new_expires_at timestamptz not null check(new_expires_at>prior_expires_at),
 probe_id uuid not null,assessment_id uuid not null,key_sha256 text not null,
 created_txid bigint not null default txid_current(),renewed_at timestamptz not null default clock_timestamp(),
 unique(run_id,renewal_sequence)
);
create function wf_managed_renewal_immutable() returns trigger language plpgsql as $$
begin
 if tg_op='DELETE' and wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
 raise exception 'reservation renewal is immutable outside A06' using errcode='23514';
end $$;
create trigger wf_managed_renewal_immutable before update or delete on wf_managed_reservation_renewal
for each row execute function wf_managed_renewal_immutable();

create or replace function wf_claim_reservation_no_reopen() returns trigger language plpgsql as $$
begin
 if tg_op='DELETE' then
  if wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
  raise exception 'claim reservations require audited cleanup' using errcode='23514';
 end if;
 if new.expires_at is distinct from old.expires_at then
  if old.state<>'RESERVED' or new.state<>'RESERVED' or not wf_managed_marked(old.run_id,'RENEW')
   or not exists(select 1 from wf_managed_reservation_renewal e where e.run_id=old.run_id and e.workflow_id=old.workflow_id
    and e.prior_expires_at=old.expires_at and e.new_expires_at=new.expires_at and e.created_txid=txid_current()) then
   raise exception 'reservation expiry requires current managed renewal' using errcode='23514';
  end if;
 end if;
 if new.run_id<>old.run_id or new.project_id<>old.project_id or new.conversation_id<>old.conversation_id
 or new.workflow_id<>old.workflow_id or new.task_id<>old.task_id or new.attempt_id<>old.attempt_id
 or new.turn_id<>old.turn_id or new.binding_id<>old.binding_id or new.binding_generation<>old.binding_generation
 or new.contract_revision<>old.contract_revision or new.fence_generation<old.fence_generation
 or new.fence_contract_revision<old.fence_contract_revision or old.state in ('REVOKED','CONSUMED')
 or (old.state='RESERVED' and new.state='PENDING') then
 raise exception 'claim reservation identity or terminal state cannot be reset' using errcode='23514';end if;
 return new;
end $$;

create function wf_managed_renew_reservation(p_run uuid,p_probe uuid,p_assessment uuid,p_key_sha text)
returns boolean language plpgsql security definer as $$
declare q wf_claim_reservation;next_expiry timestamptz;next_sequence bigint;
begin
 if not exists(select 1 from pg_locks where pid=pg_backend_pid() and granted
  and relation='task_run'::regclass and mode in ('ExclusiveLock','AccessExclusiveLock')) then
  raise exception 'managed renewal requires the actual claim table lock' using errcode='23514';
 end if;
 select * into q from wf_claim_reservation where run_id=p_run for update;
 if not found or q.state<>'RESERVED' or q.expires_at>clock_timestamp() then return false;end if;
 if not exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted
  and objsubid=1 and mode in ('ShareLock','ExclusiveLock')
  and classid=((hashtextextended('conversation-lifecycle:'||q.project_id::text,0)>>32)&4294967295)::oid
  and objid=(hashtextextended('conversation-lifecycle:'||q.project_id::text,0)&4294967295)::oid) then
  raise exception 'managed renewal requires project lifecycle protection' using errcode='23514';
 end if;
 if not exists(select 1 from wf_managed_submit_intent i join task_run r using(run_id)
  join wf_managed_execution_fence f using(execution_context_id)
  join wf_execution_context x using(execution_context_id)
  join wf_workflow w on w.workflow_id=i.workflow_id join wf_authorization_grant g on g.grant_id=w.grant_id
  join wf_binding b on b.binding_id=i.binding_id
  join wf_attempt a on a.attempt_id=i.attempt_id
  join wf_profile_qualification_probe p on p.probe_id=i.probe_id
  join wf_profile_qualification_assessment qa on qa.assessment_id=i.assessment_id and qa.probe_id=p.probe_id
  where i.run_id=p_run and r.state='QUEUED' and r.started_at is null and r.stop_requested_at is null and r.stopped_at is null
  and f.invalidated_at is null and w.lifecycle='ACTIVE' and w.recovery='NONE' and g.state='ACTIVE'
  and b.active and b.generation=i.binding_generation and b.profile_id=i.profile_id
  and a.lifecycle='ADMITTED' and a.current_turn_id=i.turn_id
  and row(x.profile_key,x.key_sha256,x.probe_id,x.assessment_id) is not distinct from row(i.profile_key,i.key_sha256,i.probe_id,i.assessment_id)
  and row(p.probe_id,qa.assessment_id,p.key_sha256) is not distinct from row(p_probe,p_assessment,p_key_sha)
  and p.phase='COMPLETE' and p.observations_sha256=i.observation_sha256 and qa.observation_sha256=p.observations_sha256 and qa.review_sha256=i.review_sha256
  and q.fence_generation=i.binding_generation and q.fence_contract_revision=i.contract_revision
  and row(r.project_id,r.conversation_id,r.user_text,r.frozen_selection,r.idempotency_key) is not distinct from row(i.project_id,i.conversation_id,i.prompt,i.selection,'workflow-run:'||i.run_id::text)
  and not exists(select 1 from wf_claim_resource where holder_run_id=p_run)
  and not exists(select 1 from wf_managed_dispatch_right where run_id=p_run)
  and row(q.project_id,q.conversation_id,q.workflow_id,q.task_id,q.attempt_id,q.turn_id,q.binding_id,q.binding_generation,q.contract_revision)
   is not distinct from row(i.project_id,i.conversation_id,i.workflow_id,i.task_id,i.attempt_id,i.turn_id,i.binding_id,i.binding_generation,i.contract_revision)
 ) then return false;end if;
 -- Paused is deliberately not a grant: renewal retains RESERVED; claim still checks the actual pause.
 next_expiry:=clock_timestamp()+interval '5 minutes';
 select coalesce(max(renewal_sequence),0)+1 into next_sequence from wf_managed_reservation_renewal where run_id=p_run;
 insert into wf_managed_reservation_renewal(renewal_id,run_id,workflow_id,renewal_sequence,prior_expires_at,new_expires_at,probe_id,assessment_id,key_sha256)
 values(gen_random_uuid(),p_run,q.workflow_id,next_sequence,q.expires_at,next_expiry,p_probe,p_assessment,p_key_sha);
 perform wf_managed_marker(p_run,'RENEW');
 update wf_claim_reservation set expires_at=next_expiry where run_id=p_run and state='RESERVED' and expires_at=q.expires_at;
 if not found then raise exception 'managed renewal changed under claim lock' using errcode='23514';end if;
 return true;
end $$;
do $pin$ declare s text:=current_schema();begin
 execute format('alter function wf_managed_large_input_bound(uuid,uuid,uuid,text,jsonb,text,text) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('alter function wf_managed_renew_reservation(uuid,uuid,uuid,text) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('revoke all on function wf_managed_renew_reservation(uuid,uuid,uuid,text) from public');
end $pin$;
