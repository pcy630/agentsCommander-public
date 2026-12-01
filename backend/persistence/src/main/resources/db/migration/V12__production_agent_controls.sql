-- Production agent controls: one latest capability snapshot per identity and a durable
-- capability/connection operation queue. The snapshot is bound to actor/agent/workspace copy/
-- state namespace/template, so two copies of the same agent never share another account's
-- catalog. A missing snapshot is reported as UNKNOWN by the read model; nothing is invented here.
-- Deliberately no V8 gap fill, no outOfOrder, no repair.

-- 1. Latest capability snapshot per exact identity. Bounded jsonb only: model ids, native model
--    names, display names and approval-mode tokens. No credential, host path or native state.
create table agent_capabilities (
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    template_id varchar(200) not null,
    -- monotonic per identity; the refresh operation reports the revision it produced.
    revision bigint not null default 0 check (revision >= 0),
    status varchar(16) not null default 'UNKNOWN' check (status in ('READY','STALE','UNAVAILABLE','UNKNOWN')),
    observed_at timestamptz,
    -- only ever written from a real probe; a template-declared version is never stored here.
    cli_version varchar(200),
    -- three independent facts; 'UNKNOWN' means "not observed", never "ok".
    installation_status varchar(16) not null default 'UNKNOWN' check (installation_status in ('READY','UNAVAILABLE','UNKNOWN')),
    authentication_status varchar(16) not null default 'UNKNOWN' check (authentication_status in ('READY','UNAVAILABLE','UNKNOWN')),
    adapter_status varchar(16) not null default 'UNKNOWN' check (adapter_status in ('READY','UNAVAILABLE','UNKNOWN')),
    models jsonb not null default '[]'::jsonb check (
        jsonb_typeof(models) = 'array'
        and jsonb_array_length(models) <= 64
        and octet_length(models::text) <= 32768
    ),
    default_model_id varchar(200),
    approval_modes jsonb not null default '[]'::jsonb check (
        jsonb_typeof(approval_modes) = 'array'
        and jsonb_array_length(approval_modes) <= 16
        and octet_length(approval_modes::text) <= 4096
    ),
    supports_tools boolean not null default false,
    supports_attachments boolean not null default false,
    supports_resume boolean not null default false,
    unavailable_reason varchar(512),
    updated_at timestamptz not null default now(),
    primary key (actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id),
    constraint agent_capabilities_default_model check (
        default_model_id is null or length(trim(default_model_id)) > 0
    ),
    constraint agent_capabilities_reason_length check (
        unavailable_reason is null or length(trim(unavailable_reason)) > 0
    ),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);

-- 2. Durable capability/connection operations. One row per accepted request; the runner claims it
--    and performs the probe outside this transaction. The identity columns pin the exact tuple the
--    operation was accepted for, so a GET always returns the same identity.
create table agent_operations (
    operation_id uuid primary key,
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    template_id varchar(200) not null,
    operation varchar(32) not null check (operation in ('CAPABILITY_REFRESH','CONNECTION_CHECK')),
    idempotency_key varchar(200) not null check (length(trim(idempotency_key)) > 0),
    payload_hash char(64) not null,
    status varchar(24) not null default 'REQUESTED' check (
        status in ('REQUESTED','WAITING_FOR_IDLE','RUNNING','SUCCEEDED','FAILED')
    ),
    claim_token uuid,
    claimed_at timestamptz,
    deadline_at timestamptz,
    -- a specific, machine-readable failure; null while the operation is live or succeeded.
    error_code varchar(64),
    -- bounded projection: the produced revision plus the observed status. No credential or raw frame.
    result jsonb not null default '{}'::jsonb check (
        jsonb_typeof(result) = 'object' and octet_length(result::text) <= 4096
    ),
    revision bigint not null default 0 check (revision >= 0),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint agent_operations_idem unique (actor_id, idempotency_key),
    constraint agent_operations_claim_shape check (
        (status = 'RUNNING' and claim_token is not null)
        or (status <> 'RUNNING' and claim_token is null)
    ),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
-- Queued work is claimed oldest-first; the running set stays tiny because probes are one-at-a-time.
create index agent_operations_queue on agent_operations(status, created_at, operation_id);

-- 3. Frozen execution preferences per task. A task's model and approval mode are resolved against the
--    capability snapshot inside the enqueue transaction and never change afterwards, so a later
--    directory refresh (or defaults change) cannot reinterpret an already-accepted task. The client
--    only chooses requestedModelId + approvalMode; the resolved model, native approval policy, sandbox
--    mode and capability revision are frozen by the server and are never fabricated.
--
--    LEGACY SEMANTICS: execution_legacy defaults to true, so every task row written before this
--    migration (and every direct test fixture that inserts a task without these columns) is honestly
--    marked legacy. A legacy task carries no frozen config and keeps the adapter's documented native
--    default; it is never back-filled with the current default model. New submit requests write
--    execution_legacy = false together with the full frozen config.
alter table tasks
    add column execution_requested_model_id varchar(200),
    add column execution_resolved_model varchar(200),
    add column execution_approval_mode varchar(16),
    add column execution_native_approval_policy varchar(40),
    add column execution_native_sandbox varchar(64),
    add column execution_capability_revision varchar(64),
    add column execution_effective jsonb,
    add column execution_observed_at timestamptz,
    add column execution_legacy boolean not null default true,
    add constraint tasks_execution_approval_mode check (
        execution_approval_mode is null or execution_approval_mode in ('on-request','read-only','full-access')
    ),
    -- all-or-none guard: either the task is legacy, or every frozen field is present.
    add constraint tasks_execution_frozen_complete check (
        execution_legacy
        or (
            execution_requested_model_id is not null
            and execution_resolved_model is not null
            and execution_approval_mode is not null
            and execution_native_approval_policy is not null
            and execution_native_sandbox is not null
            and execution_capability_revision is not null
        )
    );
