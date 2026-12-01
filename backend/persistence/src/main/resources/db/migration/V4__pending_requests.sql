create table pending_requests (
    request_id uuid primary key,
    actor_id uuid not null,
    session_id uuid not null,
    task_id uuid not null,
    runtime_id uuid not null references runtime_bindings(runtime_id),
    runtime_epoch bigint not null check (runtime_epoch > 0),
    native_request_id varchar(202) not null,
    native_thread_id varchar(200) not null,
    native_turn_id varchar(200) not null,
    kind varchar(200) not null,
    payload jsonb not null,
    status varchar(24) not null check (status in ('pending','unsupported','response_queued','dispatching','responded','stale','expired','unknown')),
    answer_command_id uuid unique references commands(command_id),
    answer_hash char(64),
    created_at timestamptz not null default now(),
    unique(runtime_id,runtime_epoch,native_request_id),
    foreign key (task_id,actor_id) references tasks(task_id,actor_id),
    foreign key (session_id,actor_id) references sessions(session_id,actor_id)
);
create index pending_requests_owned on pending_requests(actor_id,session_id,created_at);
-- Different retry keys still name one original interaction command.
create table command_retry_keys (
    actor_id uuid not null,
    operation varchar(32) not null,
    idempotency_key varchar(200) not null,
    command_id uuid not null references commands(command_id),
    payload_hash char(64) not null,
    primary key(actor_id,operation,idempotency_key)
);
-- Cancellation is a durable one-shot interrupt attempt; recovery may stop but never re-interrupt.
create table cancellation_attempts (
    command_id uuid primary key references commands(command_id),
    task_id uuid not null unique references tasks(task_id),
    runtime_id uuid references runtime_bindings(runtime_id),
    runtime_epoch bigint,
    detail varchar(64) not null default 'queued',
    created_at timestamptz not null default now()
);
-- Survives event payload pruning; Task9 retention must preserve replay identities.
create table native_completion_receipts (
    event_id uuid primary key,
    fingerprint char(64) not null,
    version bigint not null check (version > 0)
);
