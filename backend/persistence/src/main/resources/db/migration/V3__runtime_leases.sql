-- Retain generations and attempts after stop. Never replay an attempted command.
create table runtime_bindings (
    runtime_id uuid primary key,
    actor_id uuid not null,
    session_id uuid not null,
    task_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    agent_id uuid not null,
    resource_profile_id varchar(32) not null,
    template_id varchar(200) not null,
    epoch bigint not null check (epoch > 0),
    status varchar(16) not null check (status in ('RESERVED','RUNNING','UNKNOWN','STOPPED')),
    container_id text,
    created_at timestamptz not null default now(),
    foreign key (task_id,actor_id) references tasks(task_id,actor_id),
    foreign key (session_id,actor_id,workspace_copy_id,state_namespace_id) references sessions(session_id,actor_id,workspace_copy_id,state_namespace_id),
    foreign key (agent_id,actor_id,state_namespace_id) references agents(agent_id,actor_id,state_namespace_id)
);
create unique index runtime_session_lease on runtime_bindings(session_id) where status <> 'STOPPED';
create unique index runtime_copy_lease on runtime_bindings(workspace_copy_id) where status <> 'STOPPED';
create unique index runtime_state_lease on runtime_bindings(state_namespace_id) where status <> 'STOPPED';
create table dispatch_attempts (
    command_id uuid primary key references commands(command_id),
    runtime_id uuid not null unique references runtime_bindings(runtime_id),
    status varchar(24) not null check (status in ('RESERVED','LAUNCHING','TURN_PENDING','ACKNOWLEDGED','UNKNOWN','STOPPED')),
    native_turn_id text,
    created_at timestamptz not null default now()
);
alter table commands add column next_dispatch_at timestamptz not null default now();
alter table commands add column dispatch_blocked_reason varchar(64);
