create table runtime_prompt_catalog (
 session_id uuid primary key,
 actor_id uuid not null,
 agent_id uuid not null,
 workspace_copy_id uuid not null,
 state_namespace_id uuid not null,
 runtime_id uuid not null references runtime_bindings(runtime_id),
 runtime_epoch bigint not null,
 native_thread_id varchar(200) not null,
 observed_at timestamptz not null,
 status varchar(16) not null check(status in ('fresh','stale','unavailable')),
 curated jsonb not null check(octet_length(curated::text)<=262144),
 foreign key(session_id,actor_id,workspace_copy_id,state_namespace_id) references sessions(session_id,actor_id,workspace_copy_id,state_namespace_id),
 foreign key(agent_id,actor_id,state_namespace_id) references agents(agent_id,actor_id,state_namespace_id)
);
alter table commands add column session_id uuid;
alter table commands add constraint commands_session_owner foreign key(session_id,actor_id) references sessions(session_id,actor_id);
