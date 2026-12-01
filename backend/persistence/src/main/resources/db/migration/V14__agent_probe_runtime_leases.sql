-- Capability probe runtime leases. A probe is a real owned native runtime, so it must be admitted and
-- released through the same durable lease discipline the business dispatch already uses. It is kept in
-- its own table on purpose: a probe is not a task, so it must never create a fake task/session row and
-- must never reuse runtime_bindings, and the two generations can be told apart unambiguously.
--
-- Deliberately no V8 gap fill, no outOfOrder, no repair.
--
-- RESERVED/RUNNING/UNKNOWN all hold the copy/state lease: none of them is a proven release. Only a real
-- proof may reach STOPPED, where "proof" is EITHER a stop result that is both confirmed and child-free
-- (stop_confirmed + stop_descendants_empty) OR an authoritative-inventory absence proof recorded by the
-- owning manager (release_proven). A bare STOPPED is refused by the check constraint.
create table agent_probe_runtime_leases (
    runtime_id uuid primary key,
    -- the owning agent_operations row plus the exact claim token that took the lease.
    operation_id uuid not null,
    claim_token uuid not null,
    -- the complete registered tuple the probe ran for; identical shape to the business binding identity.
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    resource_profile_id varchar(32) not null,
    template_id varchar(200) not null,
    epoch bigint not null check (epoch > 0),
    status varchar(16) not null check (status in ('RESERVED','RUNNING','UNKNOWN','STOPPED')),
    -- the authoritative container receipt once a probe actually started; null while only reserved.
    container_id text,
    -- the stop result, recorded verbatim; never true unless the helper actually said so.
    stop_confirmed boolean not null default false,
    stop_descendants_empty boolean not null default false,
    -- true only when this generation is provably released: a complete stop proof, or an authoritative
    -- inventory absence proof taken by the manager that owns the lease.
    release_proven boolean not null default false,
    -- a specific, bounded reason, kept on an UNKNOWN generation and on an absence-proven release.
    failure_reason varchar(200),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint agent_probe_runtime_leases_stopped_proof check (
        status <> 'STOPPED' or ((stop_confirmed and stop_descendants_empty) or release_proven)
    ),
    constraint agent_probe_runtime_leases_reason_length check (
        failure_reason is null or length(trim(failure_reason)) > 0
    ),
    foreign key (operation_id) references agent_operations(operation_id),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);

-- At most one live probe generation per copy, per state and per accepted operation. STOPPED rows are
-- retained as generation history, exactly like runtime_bindings, so epoch allocation stays monotonic.
create unique index probe_runtime_copy_lease on agent_probe_runtime_leases(workspace_copy_id) where status <> 'STOPPED';
create unique index probe_runtime_state_lease on agent_probe_runtime_leases(state_namespace_id) where status <> 'STOPPED';
create unique index probe_runtime_operation_lease on agent_probe_runtime_leases(operation_id) where status <> 'STOPPED';

-- Recovery scans every not-provably-released generation; the running set stays tiny because probes are
-- one-at-a-time.
create index agent_probe_runtime_leases_unresolved on agent_probe_runtime_leases(status, created_at, runtime_id)
    where status <> 'STOPPED';
