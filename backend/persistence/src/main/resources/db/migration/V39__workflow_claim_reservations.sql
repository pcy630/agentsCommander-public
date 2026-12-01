-- Draft BE103 layer. V37 is shared; choose/apply the reviewed V38 before V39.
-- No foreign key from this claim-side layer into workflow, project or task_run:
-- claim holds task_run before these rows and must not acquire reverse parent locks.
create table wf_claim_scan_progress (
    project_id uuid primary key,
    round_active boolean not null default false,
    high_seq bigint,
    high_run_id uuid,
    cursor_seq bigint not null default 0,
    cursor_run_id uuid not null default '00000000-0000-0000-0000-000000000000',
    round_number bigint not null default 0 check(round_number>=0),
    check ((high_seq is null)=(high_run_id is null)),
    check (not round_active or high_seq is not null)
);
create table wf_claim_reservation (
    run_id uuid primary key,
    project_id uuid not null,
    conversation_id uuid not null,
    workflow_id uuid not null,
    task_id uuid not null,
    attempt_id uuid not null,
    turn_id uuid not null,
    binding_id uuid not null,
    binding_generation bigint not null check(binding_generation>0),
    fence_generation bigint not null check(fence_generation>0),
    contract_revision bigint not null check(contract_revision>=0),
    fence_contract_revision bigint not null check(fence_contract_revision>=0),
    state text not null check(state in ('PENDING','RESERVED','CONSUMED','REVOKED')),
    expires_at timestamptz not null,
    consumed_at timestamptz,
    consumed_txid bigint,
    check ((state='CONSUMED')=(consumed_at is not null)),
    check ((state='CONSUMED')=(consumed_txid is not null))
);
create table wf_claim_resource (
    resource_key text primary key check(length(resource_key) between 1 and 512),
    holder_run_id uuid,
    holder_project_id uuid,
    check ((holder_run_id is null)=(holder_project_id is null))
);
create table wf_claim_reservation_resource (
    run_id uuid not null,
    resource_key text not null,
    primary key(run_id,resource_key)
);

-- Identity is independent of workflow/project/task_run foreign keys. UNKNOWN is
-- deliberate: neither a missing wf_turn nor an absent reservation proves legacy.
-- Existing wf_turn facts establish MANAGED; other pre-upgrade runs stay UNKNOWN.
-- Stop turn writers first, then wait for the existing task_run claim/admit lock.
-- Normal claim takes no wf_turn row lock while holding task_run.
lock table wf_turn in share row exclusive mode;
lock table task_run in access exclusive mode;
create table wf_run_identity (
    run_id uuid primary key,
    identity_kind text not null check(identity_kind in ('LEGACY','MANAGED','UNKNOWN')),
    created_txid bigint not null default txid_current(),
    created_at timestamptz not null default now()
);
insert into wf_run_identity(run_id,identity_kind)
    select run_id,'MANAGED' from wf_turn on conflict do nothing;
insert into wf_run_identity(run_id,identity_kind)
    select run_id,'UNKNOWN' from task_run on conflict do nothing;

create function wf_run_identity_created_here() returns trigger language plpgsql as $$
begin
    new.created_txid:=txid_current();
    return new;
end $$;
create trigger wf_run_identity_created_here before insert on wf_run_identity
    for each row execute function wf_run_identity_created_here();
create function wf_run_identity_immutable() returns trigger language plpgsql as $$
begin
    raise exception 'run identity cannot be changed, removed or cleared' using errcode='23514';
end $$;
create trigger wf_run_identity_no_update_or_delete before update or delete on wf_run_identity
    for each row execute function wf_run_identity_immutable();
create trigger wf_run_identity_no_truncate before truncate on wf_run_identity
    for each statement execute function wf_run_identity_immutable();

-- A fixed workflow turn or a managed reservation establishes identity before
-- native admission. A competing legacy/unknown admission wins or loses on this
-- unique key; it can never be silently relabelled after it becomes visible.
create function wf_establish_managed_identity() returns trigger language plpgsql as $$
declare kind text;
begin
    insert into wf_run_identity(run_id,identity_kind) values(new.run_id,'MANAGED') on conflict do nothing;
    select identity_kind into kind from wf_run_identity where run_id=new.run_id;
    if kind is distinct from 'MANAGED' then
        raise exception 'run identity already established as non-managed' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_turn_managed_identity before insert on wf_turn
    for each row execute function wf_establish_managed_identity();
create trigger wf_reservation_managed_identity before insert on wf_claim_reservation
    for each row execute function wf_establish_managed_identity();
create function wf_reservation_not_preconsumed() returns trigger language plpgsql as $$
begin
    if new.state='CONSUMED' then
        raise exception 'reservation cannot be inserted as consumed' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_reservation_not_preconsumed before insert on wf_claim_reservation
    for each row execute function wf_reservation_not_preconsumed();

-- An existing legacy API does not itself establish trusted legacy provenance.
-- Until a trusted Host resolver supplies LEGACY before admit, new unidentified
-- runs remain UNKNOWN and cannot claim. There is intentionally no production
-- Java API in this candidate that can declare an arbitrary run to be legacy.
create function wf_identity_before_admit() returns trigger language plpgsql as $$
declare kind text; identity_txid bigint;
begin
    -- The only new task_run is an unstarted admission. This trigger does not
    -- rewrite historical rows or infer authorization for pre-migration runs.
    if new.state is distinct from 'QUEUED' or new.started_at is not null
       or new.stop_requested_at is not null or new.stopped_at is not null
       or new.ended_at is not null or new.end_reason is not null
       or new.native_outcome is not null then
        raise exception 'run admission must be pristine and unstarted' using errcode='23514';
    end if;
    insert into wf_run_identity(run_id,identity_kind) values(new.run_id,'UNKNOWN') on conflict do nothing;
    select identity_kind,created_txid into kind,identity_txid from wf_run_identity where run_id=new.run_id;
    if kind='MANAGED' and identity_txid=txid_current() then
        raise exception 'managed run identity must commit before independent admit' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_identity_before_admit before insert on task_run
    for each row execute function wf_identity_before_admit();

-- First execution acquisition and reservation consumption must share a
-- transaction. The xid is atomicity evidence, not Host qualification.
create function wf_reservation_consumption_txid() returns trigger language plpgsql as $$
begin
    if new.state='CONSUMED' and old.state<>'CONSUMED' then new.consumed_txid:=txid_current(); end if;
    return new;
end $$;
create trigger wf_reservation_consumption_txid before update of state on wf_claim_reservation
    for each row execute function wf_reservation_consumption_txid();
create function wf_identity_fence_start() returns trigger language plpgsql as $$
declare kind text;
begin
    -- Fixed identity and execution/stop facts cannot be rewritten to make an
    -- already-started row look like a new admission or another scoped run.
    if new.run_id is distinct from old.run_id or new.project_id is distinct from old.project_id
       or new.conversation_id is distinct from old.conversation_id then
        raise exception 'run identity and scope are immutable' using errcode='23514';
    end if;
    if (old.started_at is not null and new.started_at is distinct from old.started_at)
       or (old.stop_requested_at is not null and new.stop_requested_at is distinct from old.stop_requested_at)
       or (old.stopped_at is not null and new.stopped_at is distinct from old.stopped_at) then
        raise exception 'run start and stop facts cannot be reset' using errcode='23514';
    end if;
    -- A committed settlement is one immutable aggregate, including a NULL
    -- native outcome. Stop proof and other independent facts may arrive later.
    -- These checks precede both first-start/resume returns below.
    if old.state='ENDED' then
        if new.state is distinct from old.state
           or new.ended_at is distinct from old.ended_at
           or new.end_reason is distinct from old.end_reason
           or new.native_outcome is distinct from old.native_outcome then
            raise exception 'terminal run and its settlement facts are immutable' using errcode='23514';
        end if;
    elsif new.state='ENDED' then
        -- A dirty historical nonterminal row requires separate audited
        -- recovery; do not turn its existing partial facts into a settlement.
        if old.ended_at is not null or old.end_reason is not null or old.native_outcome is not null
           or new.ended_at is null or new.end_reason is null then
            raise exception 'settlement requires a clean run and complete terminal facts' using errcode='23514';
        end if;
    else
        if new.ended_at is distinct from old.ended_at
           or new.end_reason is distinct from old.end_reason
           or new.native_outcome is distinct from old.native_outcome then
            raise exception 'terminal facts require a settlement transition' using errcode='23514';
        end if;
        -- Keep the safe-stop path for dirty pre-migration rows, but never
        -- acquire or resume execution on one. Existing running writers still
        -- require the independent migration audit and stop-proof protocol.
        if (old.ended_at is not null or old.end_reason is not null or old.native_outcome is not null)
           and ((old.started_at is null and new.started_at is not null)
                or (old.state<>'RUNNING' and new.state='RUNNING')) then
            raise exception 'dirty historical run cannot acquire execution' using errcode='23514';
        end if;
    end if;
    if (old.state in ('STOPPING','ENDED') and new.state in ('QUEUED','RUNNING','WAITING'))
       or (new.state='QUEUED' and (old.state<>'QUEUED' or new.started_at is not null)) then
        raise exception 'run cannot reenter an earlier execution state' using errcode='23514';
    end if;
    if new.state in ('RUNNING','WAITING') and new.started_at is null then
        raise exception 'active run requires a fixed started_at' using errcode='23514';
    end if;
    if old.started_at is null and new.started_at is not null then
        if old.state<>'QUEUED' or new.state<>'RUNNING'
           or old.stop_requested_at is not null or new.stop_requested_at is not null
           or old.stopped_at is not null or new.stopped_at is not null then
            raise exception 'first start requires an unstopped queued run' using errcode='23514';
        end if;
        select identity_kind into kind from wf_run_identity where run_id=new.run_id;
        if kind='LEGACY' then return new; end if;
        if kind='MANAGED' and exists(select 1 from wf_claim_reservation
            where run_id=new.run_id and project_id=new.project_id and conversation_id=new.conversation_id
              and state='CONSUMED' and consumed_txid=txid_current()) then
            return new;
        end if;
        raise exception 'run identity not qualified for first start' using errcode='23514';
    end if;
    if old.started_at is not null and old.state<>'RUNNING' and new.state='RUNNING' then
        if old.state<>'WAITING' or old.stop_requested_at is not null or new.stop_requested_at is not null
           or old.stopped_at is not null or new.stopped_at is not null then
            raise exception 'only an unstopped waiting run can resume' using errcode='23514';
        end if;
        select identity_kind into kind from wf_run_identity where run_id=new.run_id;
        if kind='LEGACY' then return new; end if;
        if kind='MANAGED' and exists(select 1 from wf_claim_reservation
            where run_id=new.run_id and project_id=new.project_id and conversation_id=new.conversation_id
              and state='CONSUMED') then
            return new;
        end if;
        raise exception 'run identity not qualified to resume' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_identity_fence_start before update on task_run
    for each row execute function wf_identity_fence_start();
create function wf_claim_reservation_no_reopen() returns trigger language plpgsql as $$
begin
    if tg_op='DELETE' then raise exception 'claim reservations require audited cleanup' using errcode='23514'; end if;
    if new.run_id<>old.run_id or new.project_id<>old.project_id or new.conversation_id<>old.conversation_id
       or new.workflow_id<>old.workflow_id or new.task_id<>old.task_id or new.attempt_id<>old.attempt_id
       or new.turn_id<>old.turn_id or new.binding_id<>old.binding_id
       or new.binding_generation<>old.binding_generation or new.contract_revision<>old.contract_revision
       or new.expires_at<>old.expires_at or new.fence_generation<old.fence_generation
       or new.fence_contract_revision<old.fence_contract_revision or old.state in ('REVOKED','CONSUMED')
       or (old.state='RESERVED' and new.state='PENDING') then
        raise exception 'claim reservation identity or terminal state cannot be reset' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_claim_reservation_no_reopen before update or delete on wf_claim_reservation
    for each row execute function wf_claim_reservation_no_reopen();

-- BE107 has not implemented terminal+stop-proof release. Neither expiry nor
-- a terminal row is sufficient to clear or replace a durable resource holder.
create function wf_claim_resource_no_unproven_release() returns trigger language plpgsql as $$
begin
    if tg_op='DELETE' then
        if old.holder_run_id is not null then raise exception 'held resource requires stop-proof release' using errcode='23514'; end if;
        return old;
    end if;
    if new.resource_key<>old.resource_key or
       (old.holder_run_id is not null and (new.holder_run_id is distinct from old.holder_run_id
           or new.holder_project_id is distinct from old.holder_project_id)) then
        raise exception 'held resource requires stop-proof release' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_claim_resource_no_unproven_release before update or delete on wf_claim_resource
    for each row execute function wf_claim_resource_no_unproven_release();

-- Once a reservation leaves PENDING, its required resource set is immutable.
-- The reservation row is the sole serialization/fence point for that set.
create function wf_claim_resource_set_pending() returns trigger language plpgsql as $$
declare owner_id uuid; owner_state text;
begin
    if tg_op='UPDATE' then raise exception 'resource identity is immutable' using errcode='23514'; end if;
    if tg_op='DELETE' then owner_id:=old.run_id; else owner_id:=new.run_id; end if;
    select state into owner_state from wf_claim_reservation where run_id=owner_id for update;
    if owner_state is distinct from 'PENDING' then
        raise exception 'resource set requires pending reservation' using errcode='23514';
    end if;
    if tg_op='DELETE' then return old; else return new; end if;
end $$;
create trigger wf_claim_resource_set_pending before insert or update or delete on wf_claim_reservation_resource
    for each row execute function wf_claim_resource_set_pending();
