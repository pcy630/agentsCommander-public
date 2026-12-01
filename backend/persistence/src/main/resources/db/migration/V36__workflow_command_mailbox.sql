-- BE-102: managed command receipts and durable message eligibility, separate from task_run.
alter table wf_workflow add column workflow_seq bigint not null default 0 check (workflow_seq >= 0);

create table wf_command_inbox (
    actor_id uuid not null,
    project_id uuid not null,
    workflow_id uuid not null,
    command_id uuid not null,
    command_type text not null,
    canonical_command text not null,
    payload_digest text not null check (payload_digest ~ '^sha256:[0-9a-f]{64}$'),
    receipt jsonb not null check (jsonb_typeof(receipt) = 'object'),
    persisted_at timestamptz not null,
    primary key(actor_id, project_id, workflow_id, command_id),
    foreign key(workflow_id, project_id) references wf_workflow(workflow_id, project_id)
);

create table wf_mailbox (
    workflow_id uuid not null,
    binding_id uuid not null,
    next_seq bigint not null default 1 check (next_seq > 0),
    primary key(workflow_id, binding_id),
    foreign key(binding_id, workflow_id) references wf_binding(binding_id, workflow_id)
);

create table wf_logical_message (
    logical_message_id uuid primary key,
    workflow_id uuid not null references wf_workflow(workflow_id),
    task_id uuid not null,
    attempt_id uuid not null,
    sender_actor_id uuid not null,
    binding_id uuid not null,
    binding_generation bigint not null check (binding_generation > 0),
    contract_revision bigint not null check (contract_revision >= 0),
    created_at timestamptz not null,
    unique(logical_message_id, workflow_id),
    foreign key(task_id, workflow_id) references wf_task(task_id, workflow_id),
    foreign key(attempt_id, task_id) references wf_attempt(attempt_id, task_id),
    foreign key(binding_id, workflow_id) references wf_binding(binding_id, workflow_id)
);

create table wf_message_version (
    message_id uuid primary key,
    logical_message_id uuid not null references wf_logical_message(logical_message_id),
    message_revision bigint not null check (message_revision >= 0),
    body text not null,
    body_digest text not null check (body_digest ~ '^sha256:[0-9a-f]{64}$'),
    created_at timestamptz not null,
    unique(logical_message_id, message_revision),
    unique(message_id, logical_message_id)
);

create table wf_queue_slot (
    queue_item_id uuid primary key,
    workflow_id uuid not null,
    binding_id uuid not null,
    logical_message_id uuid not null,
    message_id uuid not null,
    mailbox_seq bigint not null check (mailbox_seq > 0),
    queue_revision bigint not null default 0 check (queue_revision >= 0),
    queue_state text not null default 'QUEUED' check (queue_state in ('QUEUED','CLAIMED','SETTLED','WITHDRAWN','EXPIRED')),
    requested_mode text not null check (requested_mode in ('NEXT_SAFE_BOUNDARY','STEER_PREFERRED','STEER_REQUIRED')),
    acceptance_mode text not null check (acceptance_mode in ('TOOL_ACK','BOUNDARY_MANIFEST','RESTRICTED_TWO_TURN')),
    unique(workflow_id, binding_id, mailbox_seq),
    unique(logical_message_id),
    unique(queue_item_id, workflow_id),
    foreign key(workflow_id, binding_id) references wf_mailbox(workflow_id, binding_id),
    foreign key(logical_message_id, workflow_id) references wf_logical_message(logical_message_id, workflow_id),
    foreign key(message_id, logical_message_id) references wf_message_version(message_id, logical_message_id)
);

create table wf_event (
    workflow_id uuid not null references wf_workflow(workflow_id),
    workflow_seq bigint not null check (workflow_seq > 0),
    event_id uuid not null unique,
    causation_id uuid not null,
    event_json jsonb not null check (jsonb_typeof(event_json)='object'),
    created_at timestamptz not null,
    unique(event_id, workflow_id),
    primary key(workflow_id, workflow_seq)
);

create table wf_outbox (
    effect_id uuid primary key,
    workflow_id uuid not null references wf_workflow(workflow_id),
    event_id uuid not null references wf_event(event_id),
    effect_kind text not null check (effect_kind in ('ELIGIBILITY')),
    state text not null default 'PENDING' check (state in ('PENDING','CONSUMED')),
    created_at timestamptz not null,
    unique(event_id, effect_kind),
    foreign key(event_id, workflow_id) references wf_event(event_id, workflow_id)
);
create index wf_outbox_pending on wf_outbox(created_at, effect_id) where state='PENDING';

create table wf_consumer_inbox (
    consumer_id text not null,
    effect_id uuid not null references wf_outbox(effect_id),
    consumed_at timestamptz not null default now(),
    primary key(consumer_id, effect_id)
);

-- Withdrawal is a durable tombstone; no message body, command or receipt is erased.
create table wf_queue_withdrawal (
    queue_item_id uuid primary key references wf_queue_slot(queue_item_id),
    workflow_id uuid not null references wf_workflow(workflow_id),
    actor_id uuid not null,
    event_id uuid not null unique references wf_event(event_id),
    queue_revision bigint not null check (queue_revision > 0),
    withdrawn_at timestamptz not null,
    foreign key(queue_item_id, workflow_id) references wf_queue_slot(queue_item_id, workflow_id),
    foreign key(event_id, workflow_id) references wf_event(event_id, workflow_id)
);

create function wf_immutable_message_fact() returns trigger language plpgsql as $$
begin raise exception 'immutable command, event, or message fact' using errcode='23514'; end $$;
create trigger wf_command_immutable before update or delete on wf_command_inbox for each row execute function wf_immutable_message_fact();
create trigger wf_message_immutable before update or delete on wf_message_version for each row execute function wf_immutable_message_fact();
create trigger wf_logical_immutable before update or delete on wf_logical_message for each row execute function wf_immutable_message_fact();
create trigger wf_event_immutable before update or delete on wf_event for each row execute function wf_immutable_message_fact();
create trigger wf_withdrawal_immutable before update or delete on wf_queue_withdrawal for each row execute function wf_immutable_message_fact();

create function wf_queue_immutable_identity() returns trigger language plpgsql as $$
begin
    if new.queue_item_id <> old.queue_item_id or new.workflow_id <> old.workflow_id or new.binding_id <> old.binding_id
       or new.logical_message_id <> old.logical_message_id or new.message_id <> old.message_id
       or new.mailbox_seq <> old.mailbox_seq or new.requested_mode <> old.requested_mode
       or new.acceptance_mode <> old.acceptance_mode or new.queue_revision < old.queue_revision
       or (new.queue_state <> old.queue_state and new.queue_revision <> old.queue_revision + 1)
       or (old.queue_state in ('WITHDRAWN','EXPIRED','SETTLED') and new.queue_state <> old.queue_state) then
        raise exception 'queue identity or terminal state cannot be reset' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_queue_identity_immutable before update on wf_queue_slot for each row execute function wf_queue_immutable_identity();

create function wf_outbox_no_reopen() returns trigger language plpgsql as $$
begin
    if new.effect_id <> old.effect_id or new.workflow_id <> old.workflow_id or new.event_id <> old.event_id
       or new.effect_kind <> old.effect_kind or (old.state='CONSUMED' and new.state <> old.state) then
        raise exception 'outbox identity or consumed state cannot be reset' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_outbox_immutable_identity before update on wf_outbox for each row execute function wf_outbox_no_reopen();
