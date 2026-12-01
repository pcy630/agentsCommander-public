-- Approved S1/S3 only. No historical identity/source repair and no S2 witness.
alter table wf_conversation_provenance drop constraint wf_conversation_provenance_source_kind_check;
alter table wf_conversation_provenance add constraint wf_conversation_provenance_source_kind_check
 check(source_kind in ('HOST_ORDINARY_CREATE','EXISTING_CONVERSATION_FUTURE_ADMISSION_V1'));
create table wf_ordinary_future_grant (
 activation_id uuid primary key,
 provenance_id uuid not null unique references wf_conversation_provenance(provenance_id) on delete cascade,
 expected_execution_revision bigint not null check(expected_execution_revision>=0),
 granted_at timestamptz not null default clock_timestamp(), revoked_at timestamptz
);
alter table import_operation add column operation_revision bigint not null default 0 check(operation_revision>=0);
alter table import_operation add column clone_completed_at timestamptz;
alter table import_operation add column clone_completed_attempt text;
alter table import_operation add constraint import_clone_fact_pair check
 ((clone_completed_at is null)=(clone_completed_attempt is null));
-- Exactly the old production registration-pending meanings; no filesystem inference.
update import_operation set clone_completed_at=updated_at,clone_completed_attempt=attempt_directory
 where stage='CLONED' or (stage='FAILED' and failure_code in ('REGISTRATION_FAILED','MISSING_IMPORT_SELECTION'));
create table wf_import_registration_delegation (
 delegation_id uuid primary key,
 operation_id uuid not null references import_operation(operation_id) on delete cascade,
 delegation_revision bigint not null check(delegation_revision>0),
 operation_kind text not null default 'IMPORT_REGISTER' check(operation_kind='IMPORT_REGISTER'),
 expected_project_id uuid not null, expected_conversation_id uuid not null,
 host_id uuid not null references wf_host_installation(host_id),
 actor_id uuid not null, credential_generation bigint not null check(credential_generation>=0),
 verified_at timestamptz not null default clock_timestamp(), consumed_at timestamptz, consumed_txid bigint,
 revoked_at timestamptz,
 check((consumed_at is null)=(consumed_txid is null)),
 check(consumed_at is null or revoked_at is null),
 unique(operation_id,delegation_revision)
);
create unique index wf_import_delegation_live on wf_import_registration_delegation(operation_id)
 where consumed_at is null and revoked_at is null;
create unique index wf_import_delegation_consumed on wf_import_registration_delegation(operation_id)
 where consumed_at is not null;
create function wf_import_delegation_immutable() returns trigger language plpgsql as $$
begin
 if row(new.delegation_id,new.operation_id,new.delegation_revision,new.operation_kind,
   new.expected_project_id,new.expected_conversation_id,new.host_id,new.actor_id,new.credential_generation,new.verified_at)
   is distinct from row(old.delegation_id,old.operation_id,old.delegation_revision,old.operation_kind,
   old.expected_project_id,old.expected_conversation_id,old.host_id,old.actor_id,old.credential_generation,old.verified_at)
   or old.consumed_at is not null or old.revoked_at is not null then
   raise exception 'delegation facts immutable' using errcode='23514';
 end if;
 if not ((new.consumed_at is not null and new.consumed_txid=txid_current() and new.revoked_at is null)
    or (new.revoked_at is not null and new.consumed_at is null)) then
   raise exception 'delegation requires one terminal fact' using errcode='23514';
 end if;
 return new;
end $$;
create trigger wf_import_delegation_immutable before update on wf_import_registration_delegation
 for each row execute function wf_import_delegation_immutable();
create function wf_future_grant_immutable() returns trigger language plpgsql as $$
begin
 if row(new.activation_id,new.provenance_id,new.expected_execution_revision,new.granted_at)
  is distinct from row(old.activation_id,old.provenance_id,old.expected_execution_revision,old.granted_at)
  or old.revoked_at is not null or new.revoked_at is null then
  raise exception 'future grant facts immutable' using errcode='23514';
 end if;
 return new;
end $$;
create trigger wf_future_grant_immutable before update on wf_ordinary_future_grant
 for each row execute function wf_future_grant_immutable();
-- Installation/operation/request facts cannot be rebound by a late worker.
create function wf_import_operation_revision() returns trigger language plpgsql as $$
begin
 if row(new.operation_id,new.idempotency_key,new.project_id,new.source_url,new.branch,new.target_directory,new.created_at)
  is distinct from row(old.operation_id,old.idempotency_key,old.project_id,old.source_url,old.branch,old.target_directory,old.created_at)
  or new.operation_revision<>old.operation_revision+1 then
  raise exception 'import operation requires immutable scope and next revision' using errcode='23514';
 end if;
 if old.stage='REGISTERED' then raise exception 'registered import is terminal' using errcode='23514'; end if;
 if old.clone_completed_at is not null and new.attempt_directory=old.attempt_directory
  and row(new.clone_completed_at,new.clone_completed_attempt) is distinct from row(old.clone_completed_at,old.clone_completed_attempt) then
  raise exception 'clone proof cannot be erased' using errcode='23514';
 end if;
 if new.attempt_directory is distinct from old.attempt_directory
  and (old.stage<>'FAILED' or new.stage<>'CLONING' or new.clone_completed_at is not null) then
  raise exception 'new clone attempt requires failed restart' using errcode='23514';
 end if;
 return new;
end $$;
create trigger wf_import_operation_revision before update on import_operation
 for each row execute function wf_import_operation_revision();

-- Deferred checks cover both halves: a consumed delegation and REGISTERED must
-- commit together with the exact new conversation/provenance/guard/project.
create function wf_import_registration_final() returns trigger language plpgsql as $$
declare op uuid; d wf_import_registration_delegation%rowtype; o import_operation%rowtype;
begin
 if tg_table_name='import_operation' then op:=new.operation_id; else op:=new.operation_id; end if;
 select * into o from import_operation where operation_id=op;
 if not found then return null; end if;
 if tg_table_name='import_operation' and tg_op='INSERT' and not exists(
  select 1 from wf_import_registration_delegation where operation_id=op) then
  raise exception 'accepted import requires delegation in same aggregate' using errcode='23514';
 end if;
 select * into d from wf_import_registration_delegation where operation_id=op and consumed_at is not null;
 if not found then
  if o.stage='REGISTERED' then
   raise exception 'registered import requires consumed delegation' using errcode='23514';
  end if;
  return null;
 end if;
 if o.stage<>'REGISTERED' or o.conversation_id is distinct from d.expected_conversation_id
  or o.project_id<>d.expected_project_id or not exists(
   select 1 from conversation c join wf_conversation_provenance p on p.conversation_id=c.conversation_id
    join wf_conversation_guard g on g.provenance_id=p.provenance_id
    join project j on j.project_id=c.project_id
   where c.conversation_id=d.expected_conversation_id and c.project_id=d.expected_project_id
    and p.host_installation_id=d.host_id and p.project_id=d.expected_project_id
    and p.actor_id=d.actor_id and p.credential_generation=d.credential_generation
    and p.source_kind='HOST_ORDINARY_CREATE' and g.authority_kind='ORDINARY') then
  raise exception 'import registration aggregate incomplete' using errcode='23514';
 end if;
 return null;
end $$;
create constraint trigger wf_import_registration_final after insert or update on import_operation
 deferrable initially deferred for each row execute function wf_import_registration_final();
create constraint trigger wf_import_delegation_final after insert or update on wf_import_registration_delegation
 deferrable initially deferred for each row execute function wf_import_registration_final();

create function wf_future_grant_final() returns trigger language plpgsql as $$
declare pid uuid;
begin
 if tg_table_name='wf_conversation_provenance' then pid:=new.provenance_id;
 elsif tg_op='DELETE' then pid:=old.provenance_id; else pid:=new.provenance_id; end if;
 if exists(select 1 from wf_conversation_provenance where provenance_id=pid
   and source_kind='EXISTING_CONVERSATION_FUTURE_ADMISSION_V1') and not exists(
   select 1 from wf_ordinary_future_grant f join wf_conversation_guard g on g.provenance_id=f.provenance_id
    where f.provenance_id=pid) then
  raise exception 'future source requires matching grant and guard' using errcode='23514';
 end if;
 return null;
end $$;
create constraint trigger wf_future_provenance_final after insert on wf_conversation_provenance
 deferrable initially deferred for each row execute function wf_future_grant_final();
create constraint trigger wf_future_grant_final after insert or delete on wf_ordinary_future_grant
 deferrable initially deferred for each row execute function wf_future_grant_final();

do $outer$
declare s text:=current_schema();
begin
 execute format($ddl$
 create or replace function wf_identity_before_admit() returns trigger language plpgsql security definer
 set search_path=pg_catalog,%I,pg_temp as $fn$
 declare kind text; identity_txid bigint;
 begin
  -- Same row-lock domain as attach, before checking a possibly stale guard.
  perform 1 from conversation where conversation_id=new.conversation_id for key share;
  if new.state is distinct from 'QUEUED' or new.started_at is not null
   or new.stop_requested_at is not null or new.stopped_at is not null or new.ended_at is not null
   or new.end_reason is not null or new.native_outcome is not null then
   raise exception 'run admission must be pristine and unstarted' using errcode='23514';
  end if;
  insert into wf_run_identity(run_id,identity_kind) values(new.run_id,'UNKNOWN') on conflict do nothing;
  select identity_kind,created_txid into kind,identity_txid from wf_run_identity where run_id=new.run_id;
  if exists(select 1 from wf_conversation_guard where conversation_id=new.conversation_id) and kind<>'LEGACY' then
   raise exception 'guarded conversation requires signed ordinary admission' using errcode='23514';
  end if;
  if kind='MANAGED' and identity_txid=txid_current() then
   raise exception 'managed run identity must commit before independent admit' using errcode='23514';
  end if;
  if kind='LEGACY' and (identity_txid<>txid_current() or not exists(
   select 1 from wf_run_legacy_source s where s.run_id=new.run_id and s.project_id=new.project_id
    and s.conversation_id=new.conversation_id and s.created_txid=txid_current())) then
   raise exception 'legacy admission requires matching same-transaction source' using errcode='23514';
  end if;
  return new;
 end $fn$
 $ddl$,s);
 execute format($ddl$
 create or replace function wf_lock_ordinary_guard(p_host uuid,p_project uuid,p_conversation uuid)
 returns uuid language sql volatile security definer set search_path=pg_catalog,%I,pg_temp as $fn$
  select g.provenance_id from wf_conversation_guard g join wf_conversation_provenance p
   on p.provenance_id=g.provenance_id and p.host_installation_id=g.host_installation_id
    and p.project_id=g.project_id and p.conversation_id=g.conversation_id and p.source_epoch=g.guard_epoch
   where g.conversation_id=p_conversation and g.project_id=p_project and g.host_installation_id=p_host
    and g.guard_epoch=1 and g.authority_kind='ORDINARY' and p.source_version=1
    and p.source_kind in ('HOST_ORDINARY_CREATE','EXISTING_CONVERSATION_FUTURE_ADMISSION_V1')
   for update of g
 $fn$
 $ddl$,s);
 execute format($ddl$
 create function wf_attach_future_ordinary(p_activation uuid,p_provenance uuid,p_host uuid,p_project uuid,
   p_conversation uuid,p_actor uuid,p_generation bigint,p_revision bigint)
 returns void language plpgsql security definer set search_path=pg_catalog,%I,pg_temp as $fn$
 begin
  perform 1 from conversation where conversation_id=p_conversation and project_id=p_project
   and deleted_at is null and execution_revision=p_revision for update;
  if not found then raise exception 'future target conflict' using errcode='23514'; end if;
  if not exists(select 1 from wf_host_installation where singleton and host_id=p_host)
   or exists(select 1 from wf_conversation_guard where conversation_id=p_conversation)
   or exists(select 1 from wf_claim_reservation where conversation_id=p_conversation)
   or exists(select 1 from task_run t join wf_turn w on w.run_id=t.run_id where t.conversation_id=p_conversation)
   or exists(select 1 from task_run where conversation_id=p_conversation) then
   -- No S2: an unguarded target with any historic key cannot gain a guard.
   raise exception 'future target has guard, managed binding or uncovered receipts' using errcode='23514';
  end if;
  insert into wf_conversation_provenance(provenance_id,host_installation_id,project_id,conversation_id,
   source_epoch,source_kind,source_version,actor_id,credential_generation)
   values(p_provenance,p_host,p_project,p_conversation,1,'EXISTING_CONVERSATION_FUTURE_ADMISSION_V1',1,p_actor,p_generation);
  insert into wf_conversation_guard(conversation_id,provenance_id,host_installation_id,project_id,guard_epoch,authority_kind)
   values(p_conversation,p_provenance,p_host,p_project,1,'ORDINARY');
  insert into wf_ordinary_future_grant(activation_id,provenance_id,expected_execution_revision)
   values(p_activation,p_provenance,p_revision);
 end $fn$
 $ddl$,s);
 execute format($ddl$
 create function wf_revoke_future_ordinary(p_activation uuid,p_provenance uuid)
 returns void language plpgsql security definer set search_path=pg_catalog,%I,pg_temp as $fn$
 begin
  update wf_ordinary_future_grant set revoked_at=now()
   where activation_id=p_activation and provenance_id=p_provenance and revoked_at is null;
 end $fn$
 $ddl$,s);
 execute format($ddl$
 create or replace function wf_sign_ordinary_run(p_run uuid,p_provenance uuid,p_host uuid,p_project uuid,p_conversation uuid)
 returns void language plpgsql security definer set search_path=pg_catalog,%I,pg_temp as $fn$
 begin
  if not exists(select 1 from wf_conversation_guard g join wf_conversation_provenance p
    on p.provenance_id=g.provenance_id and p.host_installation_id=g.host_installation_id
    and p.project_id=g.project_id and p.conversation_id=g.conversation_id and p.source_epoch=g.guard_epoch
   where g.provenance_id=p_provenance and g.host_installation_id=p_host and g.project_id=p_project
    and g.conversation_id=p_conversation and g.guard_epoch=1 and g.authority_kind='ORDINARY' and p.source_version=1
    and (p.source_kind='HOST_ORDINARY_CREATE' or (p.source_kind='EXISTING_CONVERSATION_FUTURE_ADMISSION_V1'
     and exists(select 1 from wf_ordinary_future_grant f where f.provenance_id=p.provenance_id and f.revoked_at is null)))) then
   raise exception 'ordinary guard or future grant unavailable' using errcode='23514';
  end if;
  insert into wf_run_identity(run_id,identity_kind) values(p_run,'LEGACY');
  insert into wf_run_legacy_source(run_id,provenance_id,host_installation_id,project_id,conversation_id,source_epoch)
   values(p_run,p_provenance,p_host,p_project,p_conversation,1);
 end $fn$
 $ddl$,s);
 execute format($ddl$
 create function wf_issue_import_delegation(p_operation uuid,p_revision bigint,p_delegation uuid,p_conversation uuid,
   p_host uuid,p_actor uuid,p_generation bigint,p_previous bigint)
 returns void language plpgsql security definer set search_path=pg_catalog,%I,pg_temp as $fn$
 declare o import_operation%%rowtype; d wf_import_registration_delegation%%rowtype;
 begin
  select * into o from import_operation where operation_id=p_operation for update;
  if not found or o.operation_revision<>p_revision or o.stage='REGISTERED' then
   raise exception 'delegation operation conflict' using errcode='23514';
  end if;
  if not exists(select 1 from console_administrator where singleton and enabled and actor_id=p_actor and credential_generation=p_generation)
   or not exists(select 1 from wf_host_installation where singleton and host_id=p_host) then
   raise exception 'delegation current authority mismatch' using errcode='23514';
  end if;
  select * into d from wf_import_registration_delegation where operation_id=p_operation order by delegation_revision desc limit 1 for update;
  if found then
   if d.delegation_revision<>p_previous or d.expected_project_id<>o.project_id
    or d.expected_conversation_id<>p_conversation or d.host_id<>p_host or d.consumed_at is not null then
    raise exception 'delegation fixed target conflict' using errcode='23514';
   end if;
   if d.revoked_at is null then update wf_import_registration_delegation set revoked_at=now() where delegation_id=d.delegation_id; end if;
  elsif p_previous<>0 then raise exception 'delegation revision conflict' using errcode='23514';
  end if;
  insert into wf_import_registration_delegation(delegation_id,operation_id,delegation_revision,
   expected_project_id,expected_conversation_id,host_id,actor_id,credential_generation)
   values(p_delegation,p_operation,p_previous+1,o.project_id,p_conversation,p_host,p_actor,p_generation);
  update import_operation set operation_revision=operation_revision+1,updated_at=now() where operation_id=p_operation;
 end $fn$
 $ddl$,s);
 execute format($ddl$
 create function wf_complete_import_registration(p_operation uuid,p_delegation uuid,p_revision bigint,p_name text,p_directory text)
 returns void language plpgsql security definer set search_path=pg_catalog,%I,pg_temp as $fn$
 declare o import_operation%%rowtype; d wf_import_registration_delegation%%rowtype;
 begin
  select * into o from import_operation where operation_id=p_operation for update;
  if not found then raise exception 'import operation missing' using errcode='23514'; end if;
  select * into d from wf_import_registration_delegation where delegation_id=p_delegation and operation_id=p_operation for update;
  if not found or d.consumed_at is not null or d.revoked_at is not null or o.stage<>'CLONED'
   or o.operation_revision<>p_revision or o.clone_completed_at is null
   or o.clone_completed_attempt is distinct from o.attempt_directory or d.expected_project_id<>o.project_id
   or not exists(select 1 from console_administrator where singleton and enabled
    and actor_id=d.actor_id and credential_generation=d.credential_generation)
   or not exists(select 1 from wf_host_installation where singleton and host_id=d.host_id) then
   raise exception 'import registration permission or facts unavailable' using errcode='23514';
  end if;
  insert into project(project_id,name,canonical_directory,origin,default_provider_id)
   values(o.project_id,p_name,p_directory,o.source_url,o.requested_provider_id);
  perform wf_create_ordinary_conversation(d.expected_conversation_id,o.project_id,o.requested_provider_id,
   p_name,'AUTO',null,gen_random_uuid(),d.host_id,d.actor_id,d.credential_generation);
  update wf_import_registration_delegation set consumed_at=now(),consumed_txid=txid_current() where delegation_id=p_delegation;
  update import_operation set stage='REGISTERED',conversation_id=d.expected_conversation_id,failure_code=null,
   failure_detail=null,operation_revision=operation_revision+1,updated_at=now() where operation_id=p_operation;
 end $fn$
 $ddl$,s);
end $outer$;
revoke all on wf_ordinary_future_grant,wf_import_registration_delegation from public;
revoke all on function wf_attach_future_ordinary(uuid,uuid,uuid,uuid,uuid,uuid,bigint,bigint) from public;
revoke all on function wf_revoke_future_ordinary(uuid,uuid) from public;
revoke all on function wf_issue_import_delegation(uuid,bigint,uuid,uuid,uuid,uuid,bigint,bigint) from public;
revoke all on function wf_complete_import_registration(uuid,uuid,bigint,text,text) from public;
-- Explicit deployment grants remain required, as in V43/V44. No role creation/repair.
