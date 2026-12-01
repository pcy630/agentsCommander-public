-- B06/B07 expand. A receipt is an immutable record, not proof of external drain.
-- No maintenance role is granted by this migration; production enablement remains gated.
create table wf_projection_eligibility_audit (
    audit_id uuid primary key,
    host_id uuid not null references wf_host_installation(host_id),
    target_epoch bigint not null check (target_epoch > 1),
    audit_status text not null check (audit_status = 'VALID'),
    scanned_count bigint not null check (scanned_count >= 0),
    valid_count bigint not null check (valid_count = scanned_count),
    scope text not null check (scope = 'ALL_PENDING_ELIGIBILITY'),
    content_sha256 text not null check (content_sha256 ~ '^[0-9a-f]{64}$'),
    validator_version text not null check (length(btrim(validator_version)) > 0),
    error_counts jsonb not null check (error_counts = '{}'::jsonb),
    created_at timestamptz not null default now(),
    unique(audit_id,host_id,target_epoch,audit_status)
);

create table wf_projection_format_receipt (
    receipt_id uuid primary key,
    host_id uuid not null references wf_host_installation(host_id),
    writer_epoch bigint not null check (writer_epoch > 0),
    from_state text,
    to_state text not null check (to_state in ('DUAL_READ_LEGACY_WRITE','OLD_PROCESS_DRAINED','BYTES_WRITER_ENABLED')),
    prior_receipt_id uuid,
    prior_epoch bigint,
    coordinator_version text not null check (length(btrim(coordinator_version)) > 0),
    coordinator_digest text not null check (coordinator_digest ~ '^[0-9a-f]{64}$'),
    deployment_scope text not null check (length(btrim(deployment_scope)) > 0),
    maintenance_generation text,
    drain_attestation_digest text,
    reader_floor text not null check (length(btrim(reader_floor)) > 0),
    audit_id uuid,
    audit_status text,
    created_at timestamptz not null default now(),
    unique(receipt_id,host_id,writer_epoch,to_state),
    unique(host_id,writer_epoch),
    foreign key(prior_receipt_id,host_id,prior_epoch,from_state)
        references wf_projection_format_receipt(receipt_id,host_id,writer_epoch,to_state),
    foreign key(audit_id,host_id,writer_epoch,audit_status)
        references wf_projection_eligibility_audit(audit_id,host_id,target_epoch,audit_status),
    constraint wf_format_receipt_chain check ((case
      when writer_epoch=1 then from_state is null and prior_receipt_id is null and prior_epoch is null
        and to_state='DUAL_READ_LEGACY_WRITE' and maintenance_generation is null and drain_attestation_digest is null
      else from_state is not null and prior_receipt_id is not null and prior_epoch is not null
        and prior_epoch=writer_epoch-1 and maintenance_generation is not null
        and length(btrim(maintenance_generation))>0 and drain_attestation_digest is not null
        and drain_attestation_digest ~ '^[0-9a-f]{64}$'
        and ((from_state='DUAL_READ_LEGACY_WRITE' and to_state='OLD_PROCESS_DRAINED')
          or (from_state='OLD_PROCESS_DRAINED' and to_state in ('BYTES_WRITER_ENABLED','DUAL_READ_LEGACY_WRITE'))
          or (from_state='BYTES_WRITER_ENABLED' and to_state='DUAL_READ_LEGACY_WRITE'))
    end) is true),
    constraint wf_format_receipt_audit check ((case when to_state='BYTES_WRITER_ENABLED'
      then audit_id is not null and audit_status is not null and audit_status='VALID'
      else audit_id is null and audit_status is null end) is true)
);
create table wf_projection_format_gate (
    singleton boolean primary key default true check(singleton),
    host_id uuid not null references wf_host_installation(host_id),
    state text not null check(state in ('DUAL_READ_LEGACY_WRITE','OLD_PROCESS_DRAINED','BYTES_WRITER_ENABLED')),
    writer_epoch bigint not null check(writer_epoch>0),
    receipt_id uuid not null,
    bytes_may_exist boolean not null default false,
    reader_floor text not null check(length(btrim(reader_floor))>0),
    updated_at timestamptz not null default now(),
    foreign key(receipt_id,host_id,writer_epoch,state)
        references wf_projection_format_receipt(receipt_id,host_id,writer_epoch,to_state)
);
create function wf_format_immutable() returns trigger language plpgsql as $$
begin raise exception 'format receipt and audit are immutable' using errcode='23514'; end $$;
create trigger wf_format_receipt_immutable before update or delete on wf_projection_format_receipt for each row execute function wf_format_immutable();
create trigger wf_format_receipt_no_truncate before truncate on wf_projection_format_receipt for each statement execute function wf_format_immutable();
create trigger wf_format_audit_immutable before update or delete on wf_projection_eligibility_audit for each row execute function wf_format_immutable();
create trigger wf_format_audit_no_truncate before truncate on wf_projection_eligibility_audit for each statement execute function wf_format_immutable();
create function wf_format_gate_monotonic() returns trigger language plpgsql as $$
declare rec wf_projection_format_receipt%rowtype;
begin
    if tg_op <> 'UPDATE' then raise exception 'format gate cannot be removed' using errcode='23514'; end if;
    if new.singleton is distinct from old.singleton or new.host_id is distinct from old.host_id
      or old.writer_epoch=9223372036854775807 or new.writer_epoch<>old.writer_epoch+1
      or (old.bytes_may_exist and not new.bytes_may_exist)
      or (new.state='BYTES_WRITER_ENABLED' and not new.bytes_may_exist) then
        raise exception 'format gate identity/epoch/bytes cannot be reset' using errcode='23514';
    end if;
    select * into rec from wf_projection_format_receipt where receipt_id=new.receipt_id;
    if not found or rec.host_id<>new.host_id or rec.writer_epoch<>new.writer_epoch
      or rec.from_state is distinct from old.state or rec.to_state<>new.state
      or rec.prior_receipt_id is distinct from old.receipt_id or rec.prior_epoch is distinct from old.writer_epoch
      or rec.reader_floor is distinct from new.reader_floor then
        raise exception 'format receipt does not extend current gate' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_format_gate_update before update or delete on wf_projection_format_gate for each row execute function wf_format_gate_monotonic();
create trigger wf_format_gate_no_truncate before truncate on wf_projection_format_gate for each statement execute function wf_format_immutable();

-- Bootstrap records the installed schema, not an attestation that old processes drained.
insert into wf_projection_format_receipt(receipt_id,host_id,writer_epoch,from_state,to_state,prior_receipt_id,prior_epoch,coordinator_version,coordinator_digest,deployment_scope,reader_floor)
select gen_random_uuid(),host_id,1,null,'DUAL_READ_LEGACY_WRITE',null,null,'migration-v41',repeat('0',64),'database-installation','legacy'
from wf_host_installation where singleton;
insert into wf_projection_format_gate(host_id,state,writer_epoch,receipt_id,reader_floor)
select host_id,to_state,writer_epoch,receipt_id,reader_floor from wf_projection_format_receipt where writer_epoch=1;

-- Database fence proves format/type/target scope, not .4 schema or authority.
create function wf_eligibility_structural_fence() returns trigger language plpgsql as $$
declare ev wf_event%rowtype; slot_id uuid;
begin
    if new.effect_kind <> 'ELIGIBILITY' then return new; end if;
    select * into ev from wf_event where event_id=new.event_id and workflow_id=new.workflow_id;
    if not found or ev.payload_format is distinct from 'JSONB_V1' or ev.payload_entity_kind is not null
      or ev.event_json is null or ev.event_json->>'type' is distinct from 'ENTITY_UPSERTED'
      or ev.event_json #>> '{entity,kind}' is distinct from 'DELIVERY'
      or jsonb_typeof(ev.event_json #> '{entity,value,queueItemId}') is distinct from 'string' then
        raise exception 'eligibility requires same-scope JSONB DELIVERY event' using errcode='23514';
    end if;
    begin slot_id:=(ev.event_json #>> '{entity,value,queueItemId}')::uuid;
    exception when invalid_text_representation then
        raise exception 'eligibility queue item is not UUID' using errcode='23514';
    end;
    if not exists(select 1 from wf_queue_slot q where q.queue_item_id=slot_id and q.workflow_id=new.workflow_id) then
        raise exception 'eligibility queue item outside workflow' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_eligibility_insert_fence before insert on wf_outbox for each row execute function wf_eligibility_structural_fence();
