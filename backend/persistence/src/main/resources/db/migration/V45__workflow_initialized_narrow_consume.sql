-- Preserve the existing WORKFLOW_INITIALIZED handoff without granting the writer direct
-- wf_outbox or wf_consumer_inbox mutation. The trusted Java caller must validate the
-- exact locked event envelope with the shared decoder. No role or grant is created here.
do $outer$
declare schema_name text := current_schema();
begin
  execute format($ddl$
    create function wf_lock_pending_initialization(p_workflow uuid,p_effect uuid)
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
         and o.state='PENDING' and o.effect_kind='WORKFLOW_INITIALIZED'
       for update of o
    $fn$
  $ddl$,schema_name);

  execute format($ddl$
    create function wf_consume_initialization(
      p_host uuid,p_epoch bigint,p_reader_floor text,p_workflow uuid,p_effect uuid,p_consumer text)
    returns boolean language plpgsql security definer
    set search_path = pg_catalog, %I, pg_temp as $fn$
    declare gate wf_projection_format_gate%%rowtype; scope_host uuid; matched uuid; inserted integer;
    begin
      select * into strict gate from wf_projection_format_gate where singleton for share;
      if gate.host_id is distinct from p_host or gate.writer_epoch is distinct from p_epoch
         or gate.reader_floor is distinct from p_reader_floor
         or gate.state not in ('DUAL_READ_LEGACY_WRITE','BYTES_WRITER_ENABLED') then
        raise exception 'format gate rejected initialization consumer' using errcode='23514';
      end if;
      select host_id into scope_host from wf_workflow where workflow_id=p_workflow for update;
      if not found or scope_host is distinct from p_host then
        raise exception 'initialization workflow scope mismatch' using errcode='23514';
      end if;
      select effect_id into matched from wf_outbox where workflow_id=p_workflow and effect_id=p_effect
        and effect_kind='WORKFLOW_INITIALIZED' and state='PENDING' for update;
      if not found then return false; end if;
      if p_consumer is null or length(btrim(p_consumer))=0 then
        raise exception 'consumer required' using errcode='23514';
      end if;
      insert into wf_consumer_inbox(consumer_id,effect_id) values(p_consumer,p_effect) on conflict do nothing;
      get diagnostics inserted = row_count;
      if inserted=0 then return false; end if;
      update wf_outbox set state='CONSUMED' where effect_id=p_effect and state='PENDING';
      return true;
    end $fn$
  $ddl$,schema_name);
end $outer$;
revoke all on function wf_lock_pending_initialization(uuid,uuid) from public;
revoke all on function wf_consume_initialization(uuid,bigint,text,uuid,uuid,text) from public;
