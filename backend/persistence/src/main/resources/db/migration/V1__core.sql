-- Actor UUIDs are supplied by the authenticated boundary. Auth tables arrive separately.
create table workspaces (
    workspace_id uuid primary key,
    actor_id uuid not null,
    name varchar(200) not null check (length(trim(name)) > 0),
    unique (workspace_id, actor_id)
);
create table workspace_copies (
    workspace_copy_id uuid primary key,
    workspace_id uuid not null,
    actor_id uuid not null,
    registered_path varchar(4096) not null check (length(registered_path) > 0),
    status varchar(40) not null default 'ready',
    created_at timestamptz not null default now(),
    unique (workspace_copy_id, actor_id),
    unique (actor_id, registered_path),
    foreign key (workspace_id, actor_id) references workspaces(workspace_id, actor_id)
);
create table state_namespaces (
    state_namespace_id uuid primary key,
    actor_id uuid not null,
    unique (state_namespace_id, actor_id)
);
create table agents (
    agent_id uuid primary key,
    actor_id uuid not null,
    state_namespace_id uuid not null,
    template_id varchar(200) not null,
    unique (agent_id, actor_id),
    unique (agent_id, actor_id, state_namespace_id),
    foreign key (state_namespace_id, actor_id) references state_namespaces(state_namespace_id, actor_id)
);
create table sessions (
    session_id uuid primary key,
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    native_session_id text,
    model varchar(200),
    created_at timestamptz not null default now(),
    unique (session_id, actor_id),
    unique (session_id, actor_id, workspace_copy_id, state_namespace_id),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
create table artifacts (
    artifact_id uuid primary key,
    actor_id uuid not null,
    session_id uuid,
    storage_key varchar(4096) not null,
    mime varchar(200) not null,
    size_bytes bigint not null check (size_bytes >= 0),
    unique (artifact_id, actor_id),
    foreign key (session_id, actor_id) references sessions(session_id, actor_id)
);
create table tasks (
    task_id uuid primary key,
    actor_id uuid not null,
    session_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    text text not null check (length(trim(text)) > 0),
    may_write boolean not null default true,
    state varchar(40) not null default 'queued' check (state in ('queued','dispatching','running','waiting_user','cancelling','reconciling','succeeded','failed','cancelled','interrupted')),
    version bigint not null default 0 check (version >= 0),
    runtime_epoch bigint not null default 0 check (runtime_epoch >= 0),
    created_at timestamptz not null default now(),
    unique (task_id, actor_id),
    foreign key (session_id, actor_id) references sessions(session_id, actor_id),
    foreign key (session_id, actor_id, workspace_copy_id, state_namespace_id) references sessions(session_id, actor_id, workspace_copy_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id),
    foreign key (state_namespace_id, actor_id) references state_namespaces(state_namespace_id, actor_id)
);
create index tasks_actor_session_page on tasks(actor_id, session_id, task_id);
create table task_attachments (
    task_id uuid not null,
    actor_id uuid not null,
    artifact_id uuid not null,
    ordinal integer not null check (ordinal >= 0),
    primary key(task_id, artifact_id),
    unique(task_id, ordinal),
    foreign key (task_id, actor_id) references tasks(task_id, actor_id),
    foreign key (artifact_id, actor_id) references artifacts(artifact_id, actor_id)
);
create table commands (
    command_id uuid primary key,
    actor_id uuid not null,
    operation varchar(40) not null,
    idempotency_key varchar(200) not null check (length(trim(idempotency_key)) > 0),
    payload_hash char(64) not null,
    payload jsonb not null,
    task_id uuid,
    workspace_copy_id uuid,
    status varchar(40) not null default 'queued',
    created_at timestamptz not null default now(),
    constraint commands_actor_operation_key unique(actor_id, operation, idempotency_key),
    foreign key (task_id, actor_id) references tasks(task_id, actor_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
create index commands_pending on commands(created_at, command_id) where status = 'queued';
