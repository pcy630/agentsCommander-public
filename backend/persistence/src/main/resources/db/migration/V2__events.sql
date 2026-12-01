-- A row lock, not a sequence: allocation and publication share commit order.
create table event_clock (
    singleton boolean primary key default true check (singleton),
    last_seq bigint not null default 0 check (last_seq >= 0),
    retained_after bigint not null default 0 check (retained_after >= 0 and retained_after <= last_seq)
);
insert into event_clock(singleton) values (true);
-- Receipts outlive payload retention, including a commit whose spool acknowledgement was lost.
-- Coordinated task/session/spool history retention owns future receipt GC; never prune here.
create table event_receipts (
    event_id uuid primary key,
    seq bigint not null unique check (seq > 0),
    actor_id uuid not null,
    session_id uuid not null,
    task_id uuid,
    fingerprint char(64) not null,
    foreign key(session_id,actor_id) references sessions(session_id,actor_id),
    foreign key(task_id,actor_id) references tasks(task_id,actor_id)
);
create table events (
    seq bigint primary key check (seq > 0),
    event_id uuid not null unique,
    actor_id uuid not null,
    session_id uuid not null,
    task_id uuid,
    runtime_id uuid,
    runtime_epoch bigint,
    type varchar(80) not null,
    occurred_at timestamptz not null,
    schema_version integer not null check (schema_version = 1),
    source_type varchar(40) not null,
    payload jsonb not null check (octet_length(payload::text) <= 65536),
    foreign key(session_id,actor_id) references sessions(session_id,actor_id),
    foreign key(task_id,actor_id) references tasks(task_id,actor_id),
    check ((runtime_id is null) = (runtime_epoch is null))
);
create index events_actor_seq on events(actor_id,seq);
create index events_session_seq on events(actor_id,session_id,seq);
