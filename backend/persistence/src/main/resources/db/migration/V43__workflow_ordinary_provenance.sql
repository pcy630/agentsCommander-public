-- New ordinary provenance; no historical backfill or inference.
-- Existing UNKNOWN identities are never rewritten. Lifecycle cleanup must delete source,
-- then guard, then provenance, then task_run within one transaction.
alter table conversation add constraint wf_conversation_project_unique unique(conversation_id,project_id);
alter table wf_run_identity add constraint wf_run_identity_kind_unique unique(run_id,identity_kind);

create table wf_conversation_provenance (
    provenance_id uuid primary key,
    host_installation_id uuid not null references wf_host_installation(host_id),
    project_id uuid not null,
    conversation_id uuid not null,
    source_epoch bigint not null check(source_epoch=1),
    source_kind text not null check(source_kind='HOST_ORDINARY_CREATE'),
    source_version integer not null check(source_version=1),
    actor_id uuid not null,
    credential_generation bigint not null check(credential_generation>=0),
    created_at timestamptz not null default now(),
    unique(provenance_id,host_installation_id,project_id,conversation_id,source_epoch),
    unique(host_installation_id,project_id,conversation_id,source_epoch),
    foreign key(conversation_id,project_id) references conversation(conversation_id,project_id)
);
create table wf_conversation_guard (
    conversation_id uuid primary key,
    provenance_id uuid not null unique,
    host_installation_id uuid not null,
    project_id uuid not null,
    guard_epoch bigint not null check(guard_epoch=1),
    authority_kind text not null check(authority_kind='ORDINARY'),
    created_at timestamptz not null default now(),
    unique(provenance_id,host_installation_id,project_id,conversation_id,guard_epoch),
    foreign key(provenance_id,host_installation_id,project_id,conversation_id,guard_epoch)
      references wf_conversation_provenance(provenance_id,host_installation_id,project_id,conversation_id,source_epoch)
);
create table wf_run_legacy_source (
    run_id uuid primary key,
    identity_kind text not null default 'LEGACY' check(identity_kind='LEGACY'),
    provenance_id uuid not null,
    host_installation_id uuid not null,
    project_id uuid not null,
    conversation_id uuid not null,
    source_epoch bigint not null check(source_epoch=1),
    created_txid bigint not null default txid_current(),
    created_at timestamptz not null default now(),
    foreign key(run_id,identity_kind) references wf_run_identity(run_id,identity_kind),
    foreign key(provenance_id,host_installation_id,project_id,conversation_id,source_epoch)
      references wf_conversation_provenance(provenance_id,host_installation_id,project_id,conversation_id,source_epoch),
    foreign key(provenance_id,host_installation_id,project_id,conversation_id,source_epoch)
      references wf_conversation_guard(provenance_id,host_installation_id,project_id,conversation_id,guard_epoch)
);
create function wf_ordinary_source_immutable() returns trigger language plpgsql as $$
begin raise exception 'ordinary source is immutable' using errcode='23514'; end $$;
create trigger wf_provenance_no_update before update on wf_conversation_provenance for each row execute function wf_ordinary_source_immutable();
create trigger wf_provenance_no_truncate before truncate on wf_conversation_provenance for each statement execute function wf_ordinary_source_immutable();
create trigger wf_guard_no_update before update on wf_conversation_guard for each row execute function wf_ordinary_source_immutable();
create trigger wf_guard_no_truncate before truncate on wf_conversation_guard for each statement execute function wf_ordinary_source_immutable();
create trigger wf_legacy_source_no_update before update on wf_run_legacy_source for each row execute function wf_ordinary_source_immutable();
create trigger wf_legacy_source_no_truncate before truncate on wf_run_legacy_source for each statement execute function wf_ordinary_source_immutable();
create function wf_legacy_source_created_here() returns trigger language plpgsql as $$
begin new.created_txid:=txid_current(); new.created_at:=now(); return new; end $$;
create trigger wf_legacy_source_created_here before insert on wf_run_legacy_source for each row execute function wf_legacy_source_created_here();

-- Admission fence preserves the exact V39 pristine/MANAGED/UNKNOWN rules. It does not
-- infer LEGACY from a missing row, conversation execution state or an active session.
create or replace function wf_identity_before_admit() returns trigger language plpgsql as $$
declare kind text; identity_txid bigint;
begin
    if new.state is distinct from 'QUEUED' or new.started_at is not null
       or new.stop_requested_at is not null or new.stopped_at is not null
       or new.ended_at is not null or new.end_reason is not null or new.native_outcome is not null then
        raise exception 'run admission must be pristine and unstarted' using errcode='23514';
    end if;
    insert into wf_run_identity(run_id,identity_kind) values(new.run_id,'UNKNOWN') on conflict do nothing;
    select identity_kind,created_txid into kind,identity_txid from wf_run_identity where run_id=new.run_id;
    if kind='MANAGED' and identity_txid=txid_current() then
        raise exception 'managed run identity must commit before independent admit' using errcode='23514';
    end if;
    if kind='LEGACY' and (identity_txid<>txid_current() or not exists(
        select 1 from wf_run_legacy_source s where s.run_id=new.run_id and s.project_id=new.project_id
          and s.conversation_id=new.conversation_id and s.created_txid=txid_current())) then
        raise exception 'legacy admission requires matching same-transaction source' using errcode='23514';
    end if;
    return new;
end $$;
create function wf_legacy_source_before_start() returns trigger language plpgsql as $$
begin
    if ((old.started_at is null and new.started_at is not null)
        or (old.started_at is not null and old.state<>'RUNNING' and new.state='RUNNING'))
       and exists(select 1 from wf_run_identity where run_id=new.run_id and identity_kind='LEGACY')
       and not exists(select 1 from wf_run_legacy_source s where s.run_id=new.run_id
           and s.project_id=new.project_id and s.conversation_id=new.conversation_id) then
        raise exception 'legacy execution requires a matching source' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_legacy_source_before_start before update on task_run
    for each row execute function wf_legacy_source_before_start();
create function wf_legacy_task_scope_immutable() returns trigger language plpgsql as $$
begin
    if (new.run_id is distinct from old.run_id or new.project_id is distinct from old.project_id
         or new.conversation_id is distinct from old.conversation_id)
       and exists(select 1 from wf_run_legacy_source s where s.run_id=old.run_id) then
        raise exception 'signed legacy task scope is immutable' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_legacy_task_scope_immutable before update on task_run
    for each row execute function wf_legacy_task_scope_immutable();

-- Deferred checks query the final transaction state so lifecycle deletion may remove
-- source then task while a newly issued identity may not be committed without both.
create function wf_legacy_identity_final() returns trigger language plpgsql as $$
begin
    if new.identity_kind='LEGACY' and not exists(
        select 1 from wf_run_legacy_source s join task_run t on t.run_id=s.run_id
          and t.project_id=s.project_id and t.conversation_id=s.conversation_id
        where s.run_id=new.run_id and s.created_txid=new.created_txid and s.created_txid=txid_current()) then
        raise exception 'new legacy identity requires source and task' using errcode='23514';
    end if;
    return null;
end $$;
create constraint trigger wf_legacy_identity_final after insert on wf_run_identity
    deferrable initially deferred for each row execute function wf_legacy_identity_final();
create function wf_legacy_source_final() returns trigger language plpgsql as $$
declare rid uuid;
begin
    if tg_op='DELETE' then rid:=old.run_id; else rid:=new.run_id; end if;
    if exists(select 1 from wf_run_legacy_source where run_id=rid) <> exists(
        select 1 from wf_run_legacy_source s join task_run t on t.run_id=s.run_id
          and t.project_id=s.project_id and t.conversation_id=s.conversation_id where s.run_id=rid) then
        raise exception 'legacy source requires matching task' using errcode='23514';
    end if;
    if tg_op='DELETE' and exists(select 1 from task_run where run_id=rid)
       and not exists(select 1 from wf_run_legacy_source where run_id=rid) then
        raise exception 'legacy task requires source' using errcode='23514';
    end if;
    return null;
end $$;
create constraint trigger wf_legacy_source_final after insert or delete on wf_run_legacy_source
    deferrable initially deferred for each row execute function wf_legacy_source_final();
create function wf_legacy_task_delete_final() returns trigger language plpgsql as $$
begin
    if exists(select 1 from wf_run_legacy_source where run_id=old.run_id)
       and not exists(select 1 from task_run where run_id=old.run_id) then
        raise exception 'legacy source cannot outlive task' using errcode='23514';
    end if;
    return null;
end $$;
create constraint trigger wf_legacy_task_delete_final after delete on task_run
    deferrable initially deferred for each row execute function wf_legacy_task_delete_final();
revoke insert,update,delete,truncate on wf_conversation_provenance,wf_conversation_guard,wf_run_legacy_source from public;

-- No role is created or granted here. The owner installs schema-qualified narrow functions;
-- deployment must explicitly grant only the reviewed role after its own privilege checks.
-- They enforce structural scope, not authentication of arbitrary SQL callers.
revoke insert,update,delete,truncate on wf_run_identity from public;
do $outer$
declare schema_name text := current_schema();
begin
    execute format($ddl$
      create function wf_create_ordinary_conversation(
        p_conversation uuid,p_project uuid,p_provider text,p_title text,p_title_source text,p_recovery jsonb,
        p_provenance uuid,p_host uuid,p_actor uuid,p_generation bigint)
      returns void language plpgsql security definer
      set search_path = pg_catalog, %I, pg_temp as $fn$
      begin
        if not exists(select 1 from wf_host_installation where singleton and host_id=p_host) then
          raise exception 'ordinary host mismatch' using errcode='23514';
        end if;
        -- Always create the row here; there is no function to attach provenance to
        -- an existing conversation, even one inserted earlier in this transaction.
        insert into conversation(conversation_id,project_id,provider_id,title,title_source,recovery_config)
          values (p_conversation,p_project,p_provider,p_title,p_title_source,p_recovery);
        insert into wf_conversation_provenance
          (provenance_id,host_installation_id,project_id,conversation_id,source_epoch,source_kind,
           source_version,actor_id,credential_generation)
        values (p_provenance,p_host,p_project,p_conversation,1,'HOST_ORDINARY_CREATE',1,p_actor,p_generation);
        insert into wf_conversation_guard
          (conversation_id,provenance_id,host_installation_id,project_id,guard_epoch,authority_kind)
        values (p_conversation,p_provenance,p_host,p_project,1,'ORDINARY');
      end $fn$
    $ddl$,schema_name);
    execute format($ddl$
      create function wf_sign_ordinary_run(p_run uuid,p_provenance uuid,p_host uuid,p_project uuid,p_conversation uuid)
      returns void language plpgsql security definer
      set search_path = pg_catalog, %I, pg_temp as $fn$
      begin
        if not exists(select 1 from wf_conversation_guard g
          join wf_conversation_provenance p on p.provenance_id=g.provenance_id
            and p.host_installation_id=g.host_installation_id and p.project_id=g.project_id
            and p.conversation_id=g.conversation_id and p.source_epoch=g.guard_epoch
          where g.provenance_id=p_provenance and g.host_installation_id=p_host
            and g.project_id=p_project and g.conversation_id=p_conversation
            and g.guard_epoch=1 and g.authority_kind='ORDINARY'
            and p.source_kind='HOST_ORDINARY_CREATE' and p.source_version=1) then
          raise exception 'ordinary guard mismatch' using errcode='23514';
        end if;
        insert into wf_run_identity(run_id,identity_kind) values(p_run,'LEGACY');
        insert into wf_run_legacy_source(run_id,provenance_id,host_installation_id,project_id,conversation_id,source_epoch)
          values(p_run,p_provenance,p_host,p_project,p_conversation,1);
      end $fn$
    $ddl$,schema_name);
    execute format($ddl$
      create function wf_delete_project_ordinary_sources(p_project uuid)
      returns void language plpgsql security definer
      set search_path = pg_catalog, %I, pg_temp as $fn$
      begin
        delete from wf_run_legacy_source where project_id=p_project;
        delete from wf_conversation_guard where project_id=p_project;
        delete from wf_conversation_provenance where project_id=p_project;
      end $fn$
    $ddl$,schema_name);
end $outer$;
revoke all on function wf_create_ordinary_conversation(uuid,uuid,text,text,text,jsonb,uuid,uuid,uuid,bigint) from public;
revoke all on function wf_sign_ordinary_run(uuid,uuid,uuid,uuid,uuid) from public;
revoke all on function wf_delete_project_ordinary_sources(uuid) from public;
