-- Source migrations apply only isolated test schemas until the reviewed Task12 upgrade.
create table runtime_recovery (
    runtime_id uuid primary key references runtime_bindings(runtime_id),
    replay_state varchar(16) not null default 'OPEN' check(replay_state in ('OPEN','SETTLED','EXPIRED')),
    last_known_dispatch_status varchar(24) not null,
    stop_confirmed boolean not null default false,
    recovery_command_id uuid unique references commands(command_id),
    output_loss_acknowledged_at timestamptz,
    native_outcome varchar(16) check(native_outcome in ('UNKNOWN','succeeded','failed','cancelled','interrupted')),
    helper_retired boolean not null default false,
    updated_at timestamptz not null default now()
);
insert into runtime_recovery(runtime_id,last_known_dispatch_status)
select runtime_id,status from dispatch_attempts;
create table task_replay_fences (
    task_id uuid primary key references tasks(task_id),
    closed_at timestamptz not null default now()
);
create table runner_maintenance (
    singleton boolean primary key default true check(singleton),
    requested boolean not null default false,
    requested_at timestamptz
);
insert into runner_maintenance(singleton) values(true);
alter table event_receipts add column created_at timestamptz not null default now();
create index event_receipts_retention on event_receipts(created_at,seq);
alter table event_clock add column receipt_count bigint not null default 0 check(receipt_count>=0 and receipt_count<=100128);
update event_clock set receipt_count=(select count(*) from event_receipts);
