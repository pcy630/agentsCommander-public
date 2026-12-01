-- B06 writer primitives. Install owner must be distinct from the eventual least-privilege
-- business/writer role. No global role or grant is created here. PUBLIC gets no DML or
-- EXECUTE; deployment must grant only the reviewed writer principal after role verification.
-- These functions enforce structural scope, not the frozen .4 schema. The authorized
-- Java writer MUST run the shared decoder on the exact envelope before invoking them.
revoke insert, update, delete, truncate on wf_event, wf_outbox,
    wf_projection_format_gate, wf_projection_format_receipt, wf_projection_eligibility_audit from public;

do $outer$
declare schema_name text := current_schema();
begin
    execute format($ddl$
      create function wf_append_eligibility(
        p_host uuid,p_epoch bigint,p_reader_floor text,p_workflow uuid,p_sequence bigint,
        p_event uuid,p_causation uuid,p_occurred_at timestamptz,p_payload jsonb,p_effect uuid)
      returns void language plpgsql security definer
      set search_path = pg_catalog, %I, pg_temp as $fn$
      declare gate wf_projection_format_gate%%rowtype; scope_host uuid;
      begin
        select * into strict gate from wf_projection_format_gate where singleton for share;
        if gate.host_id is distinct from p_host or gate.writer_epoch is distinct from p_epoch
           or gate.reader_floor is distinct from p_reader_floor
           or gate.state not in ('DUAL_READ_LEGACY_WRITE','BYTES_WRITER_ENABLED') then
          raise exception 'format gate rejected eligibility writer' using errcode='23514';
        end if;
        select host_id into scope_host from wf_workflow where workflow_id=p_workflow for update;
        if not found or scope_host is distinct from p_host then
          raise exception 'eligibility workflow scope mismatch' using errcode='23514';
        end if;
        insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at)
          values(p_workflow,p_sequence,p_event,p_causation,p_payload,p_occurred_at);
        insert into wf_outbox(effect_id,workflow_id,event_id,effect_kind,created_at)
          values(p_effect,p_workflow,p_event,'ELIGIBILITY',p_occurred_at);
      end $fn$
    $ddl$,schema_name);
    execute format($ddl$
      create function wf_consume_eligibility(
        p_host uuid,p_epoch bigint,p_reader_floor text,p_workflow uuid,p_effect uuid,p_consumer text)
      returns boolean language plpgsql security definer
      set search_path = pg_catalog, %I, pg_temp as $fn$
      declare gate wf_projection_format_gate%%rowtype; scope_host uuid; matched uuid;
      begin
        select * into strict gate from wf_projection_format_gate where singleton for share;
        if gate.host_id is distinct from p_host or gate.writer_epoch is distinct from p_epoch
           or gate.reader_floor is distinct from p_reader_floor
           or gate.state not in ('DUAL_READ_LEGACY_WRITE','BYTES_WRITER_ENABLED') then
          raise exception 'format gate rejected eligibility consumer' using errcode='23514';
        end if;
        select host_id into scope_host from wf_workflow where workflow_id=p_workflow for update;
        if not found or scope_host is distinct from p_host then
          raise exception 'eligibility workflow scope mismatch' using errcode='23514';
        end if;
        select effect_id into matched from wf_outbox where workflow_id=p_workflow and effect_id=p_effect
          and effect_kind='ELIGIBILITY' and state='PENDING' for update;
        if not found then return false; end if;
        if p_consumer is null or length(btrim(p_consumer))=0 then
          raise exception 'consumer required' using errcode='23514';
        end if;
        insert into wf_consumer_inbox(consumer_id,effect_id) values(p_consumer,p_effect) on conflict do nothing;
        update wf_outbox set state='CONSUMED' where effect_id=p_effect and state='PENDING';
        return true;
      end $fn$
    $ddl$,schema_name);
end $outer$;
revoke all on function wf_append_eligibility(uuid,bigint,text,uuid,bigint,uuid,uuid,timestamptz,jsonb,uuid) from public;
revoke all on function wf_consume_eligibility(uuid,bigint,text,uuid,uuid,text) from public;
