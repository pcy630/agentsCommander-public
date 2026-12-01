-- Durable producer evidence for public CREATE. No rows are inferred by the migration.
create table wf_create_projection_source (
    workflow_id uuid primary key,
    project_id uuid not null,
    host_id uuid not null references wf_host_installation(host_id),
    actor_id uuid not null,
    command_id uuid not null,
    event_id uuid not null unique,
    effect_id uuid not null unique references wf_outbox(effect_id) on delete cascade,
    payload_digest text not null check (payload_digest ~ '^sha256:[0-9a-f]{64}$'),
    event_json jsonb not null,
    receipt jsonb not null,
    source_kind text not null check (source_kind in ('AUTHORIZED_CREATE_V54','VERIFIED_ORIGINAL_CREATE')),
    foreign key (event_id,workflow_id) references wf_event(event_id,workflow_id) on delete cascade,
    foreign key (actor_id,project_id,workflow_id,command_id)
        references wf_command_inbox(actor_id,project_id,workflow_id,command_id) on delete cascade
);
revoke all on wf_create_projection_source from public;
create trigger wf_create_source_immutable before update on wf_create_projection_source
    for each row execute function wf_immutable_message_fact();
create trigger wf_create_source_no_truncate before truncate on wf_create_projection_source
    for each statement execute function wf_immutable_message_fact();

-- A03 remains at the application entry. Only the authorized CREATE writer may call this
-- function. It creates the event itself and cannot bless an existing event or inbox row.
create function wf_write_create_registration(
    p_host uuid,p_epoch bigint,p_floor text,p_project uuid,p_workflow uuid,p_actor uuid,
    p_command uuid,p_event uuid,p_effect uuid,p_at timestamptz,p_event_json jsonb,
    p_canonical text,p_digest text,p_receipt jsonb)
returns void language plpgsql security definer as $$
begin
    if not exists (
        select 1 from wf_workflow w
        join wf_authorization_grant g using (grant_id,project_id,goal_id)
        where w.workflow_id=p_workflow and w.project_id=p_project and w.host_id=p_host
          and w.lifecycle='DRAFT' and w.phase='PREPARATION' and w.entity_revision=0 and w.workflow_seq=1
          and g.approved_by=p_actor::text and g.state='ACTIVE'
    ) or p_digest is distinct from 'sha256:'||encode(sha256(convert_to(p_canonical,'UTF8')),'hex')
      or p_receipt->'schemaVersion' is distinct from '1'::jsonb
      or p_receipt->>'commandType' is distinct from 'CREATE_WORKFLOW'
      or p_receipt->>'status' is distinct from 'PERSISTED'
      or p_receipt->'entityRevision' is distinct from '"0"'::jsonb
      or p_receipt->'workflowSeq' is distinct from '"1"'::jsonb
      or p_receipt->>'hostId' is distinct from p_host::text
      or p_receipt->>'projectId' is distinct from p_project::text
      or p_receipt->>'workflowId' is distinct from p_workflow::text
      or p_receipt->>'commandId' is distinct from p_command::text
      or p_receipt->>'payloadDigest' is distinct from p_digest
      or (p_receipt->>'persistedAt')::timestamptz is distinct from p_at
      or p_event_json#>>'{entity,value,hostId}' is distinct from p_host::text
      or p_event_json#>>'{entity,value,projectId}' is distinct from p_project::text
      or p_event_json#>>'{entity,value,workflowId}' is distinct from p_workflow::text
      or p_event_json#>>'{entity,value,lifecycle}' is distinct from 'DRAFT'
      or p_event_json#>>'{entity,value,entityRevision}' is distinct from '0'
    then raise exception 'create registration scope or receipt mismatch' using errcode='23514'; end if;
    perform wf_append_initialized_event(p_host,p_epoch,p_floor,p_workflow,1,p_event,p_command,p_at,p_event_json,p_effect);
    insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,payload_digest,receipt,persisted_at)
    values(p_actor,p_project,p_workflow,p_command,'CREATE_WORKFLOW',p_canonical,p_digest,p_receipt,p_at);
    insert into wf_create_projection_source values
        (p_workflow,p_project,p_host,p_actor,p_command,p_event,p_effect,p_digest,p_event_json,p_receipt,'AUTHORIZED_CREATE_V54');
end $$;
revoke all on function wf_write_create_registration(uuid,bigint,text,uuid,uuid,uuid,uuid,uuid,uuid,timestamptz,jsonb,text,text,jsonb) from public;

-- Owner-only, explicit enrollment. The caller must independently verify the original
-- authorized CREATE and pin its two exact payloads on the original, pre-restore database.
-- The original transaction checks corroborate that evidence and are never used by readers.
create function wf_preserve_original_create(
    p_workflow uuid,p_event uuid,p_effect uuid,p_actor uuid,p_command uuid,p_digest text,
    p_event_sha text,p_receipt_sha text)
returns boolean language plpgsql security invoker as $$
declare project uuid;
begin
    select project_id into project from wf_workflow where workflow_id=p_workflow;
    if not found then return false; end if;
    perform pg_advisory_xact_lock_shared(hashtextextended('conversation-lifecycle:'||project::text,0));
    perform 1 from wf_workflow where workflow_id=p_workflow and project_id=project for update;
    if not found then return false; end if;
    insert into wf_create_projection_source
    select w.workflow_id,w.project_id,w.host_id,c.actor_id,c.command_id,e.event_id,o.effect_id,
           c.payload_digest,e.event_json,c.receipt,'VERIFIED_ORIGINAL_CREATE'
    from wf_workflow w
    join wf_host_installation h on h.singleton and h.host_id=w.host_id
    join wf_authorization_grant g using (grant_id,project_id,goal_id)
    join wf_event e on e.workflow_id=w.workflow_id and e.workflow_seq=1 and e.event_id=p_event
    join wf_outbox o on o.workflow_id=w.workflow_id and o.event_id=e.event_id and o.effect_id=p_effect
    join wf_command_inbox c on c.workflow_id=w.workflow_id and c.project_id=w.project_id
         and c.actor_id=p_actor and c.actor_id::text=g.approved_by and c.command_id=p_command
    where w.workflow_id=p_workflow and e.causation_id=c.command_id
      and o.effect_kind='WORKFLOW_INITIALIZED' and c.command_type='CREATE_WORKFLOW'
      and e.created_at=c.persisted_at and e.created_at=o.created_at
      and e.xmin=c.xmin and
        ((o.state='PENDING' and o.xmin=e.xmin)
          or (o.state='CONSUMED' and exists(select 1 from wf_consumer_inbox i where i.effect_id=o.effect_id)))
      and e.payload_format='JSONB_V1' and e.payload_entity_kind is null
      and e.event_json#>>'{entity,kind}'='WORKFLOW' and e.event_json->>'type'='ENTITY_UPSERTED'
      and c.payload_digest=p_digest and c.payload_digest='sha256:'||encode(sha256(convert_to(c.canonical_command,'UTF8')),'hex')
      and p_event_sha=encode(sha256(convert_to(e.event_json::text,'UTF8')),'hex')
      and p_receipt_sha=encode(sha256(convert_to(c.receipt::text,'UTF8')),'hex')
    on conflict (workflow_id) do nothing;
    return found;
end $$;
revoke all on function wf_preserve_original_create(uuid,uuid,uuid,uuid,uuid,text,text,text) from public;

do $pin$ declare s text:=current_schema();begin
    execute format('alter function wf_write_create_registration(uuid,bigint,text,uuid,uuid,uuid,uuid,uuid,uuid,timestamptz,jsonb,text,text,jsonb) set search_path to pg_catalog,%I,pg_temp',s);
    execute format('alter function wf_preserve_original_create(uuid,uuid,uuid,uuid,uuid,text,text,text) set search_path to pg_catalog,%I,pg_temp',s);
end $pin$;
