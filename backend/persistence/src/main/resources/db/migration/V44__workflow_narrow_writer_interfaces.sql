-- Lock-only and narrowly scoped append interfaces for the existing writer paths.
-- Installer/owner and eventual application role must be different. This migration
-- creates no global role and grants no privilege to any role or PUBLIC.
-- The caller must still validate complete event envelopes using the shared decoder.
do $outer$
declare schema_name text := current_schema();
begin
  execute format($ddl$
    create function wf_lock_writer_gate()
    returns table(host_id uuid,state text,writer_epoch bigint,receipt_id uuid,bytes_may_exist boolean,reader_floor text)
    language sql volatile security definer set search_path = pg_catalog, %I, pg_temp as $fn$
      select g.host_id,g.state,g.writer_epoch,g.receipt_id,g.bytes_may_exist,g.reader_floor
        from wf_projection_format_gate g where g.singleton for share of g
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_lock_withdrawal_effects(p_workflow uuid,p_queue uuid)
    returns table(effect_id uuid,outbox_workflow_id uuid,outbox_event_id uuid,
      host_id uuid,project_id uuid,workflow_id uuid,workflow_seq bigint,event_id uuid,
      causation_id uuid,created_at timestamptz,payload_format text,payload_entity_kind text,
      event_json text,event_bytes bytea,event_bytes_sha256 text)
    language sql volatile security definer set search_path = pg_catalog, %I, pg_temp as $fn$
      select o.effect_id,o.workflow_id,o.event_id,w.host_id,w.project_id,
             e.workflow_id,e.workflow_seq,e.event_id,e.causation_id,e.created_at,
             e.payload_format,e.payload_entity_kind,e.event_json::text,e.event_bytes,e.event_bytes_sha256
      from wf_outbox o join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
      join wf_workflow w on w.workflow_id=o.workflow_id
      where o.workflow_id=p_workflow and o.state='PENDING' and o.effect_kind='ELIGIBILITY'
        and e.payload_format='JSONB_V1' and e.payload_entity_kind is null
        and e.event_json #>> '{entity,kind}'='DELIVERY'
        and (case when e.payload_format='JSONB_V1' and e.payload_entity_kind is null
                      and e.event_json #>> '{entity,kind}'='DELIVERY'
             then (e.event_json #>> '{entity,value,queueItemId}')::uuid end)=p_queue
      order by o.effect_id for update of o
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_lock_pending_effect(p_workflow uuid,p_effect uuid)
    returns table(effect_id uuid,outbox_workflow_id uuid,outbox_event_id uuid,
      host_id uuid,project_id uuid,workflow_id uuid,workflow_seq bigint,event_id uuid,
      causation_id uuid,created_at timestamptz,payload_format text,payload_entity_kind text,
      event_json text,event_bytes bytea,event_bytes_sha256 text)
    language sql volatile security definer set search_path = pg_catalog, %I, pg_temp as $fn$
      select o.effect_id,o.workflow_id,o.event_id,w.host_id,w.project_id,
             e.workflow_id,e.workflow_seq,e.event_id,e.causation_id,e.created_at,
             e.payload_format,e.payload_entity_kind,e.event_json::text,e.event_bytes,e.event_bytes_sha256
      from wf_outbox o join wf_workflow w on w.workflow_id=o.workflow_id
      left join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id
      where o.workflow_id=p_workflow and o.effect_id=p_effect
        and o.state='PENDING' and o.effect_kind='ELIGIBILITY'
      for update of o
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_lock_ordinary_installation()
    returns uuid language sql volatile security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
      select h.host_id from wf_host_installation h where h.singleton for share of h
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_lock_ordinary_guard(p_host uuid,p_project uuid,p_conversation uuid)
    returns uuid language sql volatile security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
      select g.provenance_id from wf_conversation_guard g
        join wf_conversation_provenance p on p.provenance_id=g.provenance_id
          and p.host_installation_id=g.host_installation_id and p.project_id=g.project_id
          and p.conversation_id=g.conversation_id and p.source_epoch=g.guard_epoch
      where g.conversation_id=p_conversation and g.project_id=p_project and g.host_installation_id=p_host
        and g.guard_epoch=1 and g.authority_kind='ORDINARY'
        and p.source_kind='HOST_ORDINARY_CREATE' and p.source_version=1
      for update of g
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_checked_writer_scope(p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint)
    returns text language plpgsql security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
    declare gate wf_projection_format_gate%%rowtype; w wf_workflow%%rowtype;
    begin
      select * into strict gate from wf_projection_format_gate where singleton for share;
      if gate.host_id is distinct from p_host or gate.writer_epoch is distinct from p_epoch
         or gate.reader_floor is distinct from p_floor
         or gate.state not in ('DUAL_READ_LEGACY_WRITE','BYTES_WRITER_ENABLED') then
        raise exception 'format gate rejected writer' using errcode='23514';
      end if;
      select * into w from wf_workflow where workflow_id=p_workflow for update;
      if not found or w.host_id is distinct from p_host or w.workflow_seq is distinct from p_sequence then
        raise exception 'workflow writer scope or sequence mismatch' using errcode='23514';
      end if;
      return gate.state;
    end $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_append_projection_event(
      p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint,p_event uuid,
      p_occurred_at timestamptz,p_kind text,p_json jsonb,p_bytes bytea,p_sha text)
    returns void language plpgsql security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
    declare gate_state text;
    begin
      gate_state:=wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,p_sequence);
      if p_kind is null or p_kind not in ('PROFILE','BINDING') or (p_json is null)=(p_bytes is null) then
        raise exception 'projection event branch mismatch' using errcode='23514';
      end if;
      if p_json is not null then
        if p_sha is not null or p_json->>'type' is distinct from 'ENTITY_UPSERTED'
          or p_json #>> '{entity,kind}' is distinct from p_kind
          or (p_json->>'eventId')::uuid is distinct from p_event
          or (p_json->>'hostId')::uuid is distinct from p_host
          or (p_json->>'workflowId')::uuid is distinct from p_workflow
          or p_json->>'workflowSeq' is distinct from p_sequence::text
          or p_json->>'causationId' is not null then
          raise exception 'projection event scope mismatch' using errcode='23514';
        end if;
        insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at)
          values(p_workflow,p_sequence,p_event,null,p_json,p_occurred_at);
      else
        if p_kind<>'PROFILE' or gate_state<>'BYTES_WRITER_ENABLED' or octet_length(p_bytes)=0
          or p_sha is null or p_sha !~ '^[0-9a-f]{64}$' then
          raise exception 'projection bytes rejected' using errcode='23514';
        end if;
        insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,payload_format,
                             payload_entity_kind,event_bytes,event_bytes_sha256,created_at)
          values(p_workflow,p_sequence,p_event,null,'UTF8_JSON_V1','PROFILE',p_bytes,p_sha,p_occurred_at);
      end if;
    end $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_append_withdrawal_event(
      p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint,p_event uuid,
      p_causation uuid,p_occurred_at timestamptz,p_queue uuid,p_revision bigint,p_json jsonb)
    returns void language plpgsql security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
    declare q wf_queue_slot%%rowtype;
    begin
      perform wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,p_sequence);
      select * into q from wf_queue_slot where workflow_id=p_workflow and queue_item_id=p_queue for update;
      if not found or q.queue_state<>'WITHDRAWN' or q.queue_revision<>p_revision
        or p_json->>'type' is distinct from 'ENTITY_UPSERTED'
        or p_json #>> '{entity,kind}' is distinct from 'DELIVERY'
        or p_json #>> '{entity,value,queueState}' is distinct from 'WITHDRAWN'
        or (p_json #>> '{entity,value,queueItemId}')::uuid is distinct from p_queue
        or p_json #>> '{entity,value,queueRevision}' is distinct from p_revision::text
        or (p_json->>'eventId')::uuid is distinct from p_event
        or (p_json->>'hostId')::uuid is distinct from p_host
        or (p_json->>'workflowId')::uuid is distinct from p_workflow
        or (p_json->>'causationId')::uuid is distinct from p_causation
        or p_json->>'workflowSeq' is distinct from p_sequence::text then
        raise exception 'withdrawal event scope mismatch' using errcode='23514';
      end if;
      insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at)
        values(p_workflow,p_sequence,p_event,p_causation,p_json,p_occurred_at);
    end $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_append_initialized_event(
      p_host uuid,p_epoch bigint,p_floor text,p_workflow uuid,p_sequence bigint,p_event uuid,
      p_causation uuid,p_occurred_at timestamptz,p_json jsonb,p_effect uuid)
    returns void language plpgsql security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
    begin
      perform wf_checked_writer_scope(p_host,p_epoch,p_floor,p_workflow,p_sequence);
      if p_sequence<>1 or p_json->>'type' is distinct from 'ENTITY_UPSERTED'
        or p_json #>> '{entity,kind}' is distinct from 'WORKFLOW'
        or (p_json->>'eventId')::uuid is distinct from p_event
        or (p_json->>'hostId')::uuid is distinct from p_host
        or (p_json->>'workflowId')::uuid is distinct from p_workflow
        or (p_json->>'causationId')::uuid is distinct from p_causation
        or p_json->>'workflowSeq' is distinct from '1' then
        raise exception 'initialized event scope mismatch' using errcode='23514';
      end if;
      insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at)
        values(p_workflow,p_sequence,p_event,p_causation,p_json,p_occurred_at);
      insert into wf_outbox(effect_id,workflow_id,event_id,effect_kind,created_at)
        values(p_effect,p_workflow,p_event,'WORKFLOW_INITIALIZED',p_occurred_at);
    end $fn$
  $ddl$,schema_name);

  -- V39/V43 task/managed admission triggers insert identity. Keep their exact
  -- bodies/checks, but run them as the schema owner under a fixed search_path;
  -- the eventual writer therefore needs no direct identity INSERT privilege.
  execute format('alter function wf_identity_before_admit() security definer set search_path = pg_catalog, %I, pg_temp',schema_name);
  execute format('alter function wf_establish_managed_identity() security definer set search_path = pg_catalog, %I, pg_temp',schema_name);
  -- GAP inserts still claim the shared EVENT/GAP sequence slot through the
  -- trigger; the writer needs no direct INSERT on that immutable slot table.
  execute format('alter function wf_claim_projection_slot() security definer set search_path = pg_catalog, %I, pg_temp',schema_name);
end $outer$;
revoke all on function wf_lock_writer_gate() from public;
revoke all on function wf_lock_withdrawal_effects(uuid,uuid) from public;
revoke all on function wf_lock_pending_effect(uuid,uuid) from public;
revoke all on function wf_lock_ordinary_installation() from public;
revoke all on function wf_lock_ordinary_guard(uuid,uuid,uuid) from public;
revoke all on function wf_checked_writer_scope(uuid,bigint,text,uuid,bigint) from public;
revoke all on function wf_append_projection_event(uuid,bigint,text,uuid,bigint,uuid,timestamptz,text,jsonb,bytea,text) from public;
revoke all on function wf_append_withdrawal_event(uuid,bigint,text,uuid,bigint,uuid,uuid,timestamptz,uuid,bigint,jsonb) from public;
revoke all on function wf_append_initialized_event(uuid,bigint,text,uuid,bigint,uuid,uuid,timestamptz,jsonb,uuid) from public;
