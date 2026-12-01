-- Project provisioning: a durable, resumable operation queue for the four fixed project verbs the
-- Runner performs through the root-owned helper. The Web layer never starts a CLI or touches the
-- filesystem itself; it only accepts a request and returns an operationId.
--
--   BROWSE      read-only, bounded one-level listing inside one allowed logical source root
--   MKDIR       create one directory segment under an allowed logical source root
--   PROVISION   materialise one isolated copy of a source directory plus the agent state
--   BIND_AGENT  complete the missing (copy, agent, state) tuple of an existing copy, never re-copy
--
-- Every row pins the exact logical root/relative path and, for agent verbs, the exact
-- (agent, state namespace, template) tuple it was accepted for, so a retry reuses the same resource
-- identity instead of rebuilding a random set of directories.
--
-- The PROVISION/BIND_AGENT rows double as the admission fence: physical preparation needs the whole
-- runtime idle, so while such a row is waiting for idle, running or verifying, new business tasks and
-- idle probes must not enter the runtime — otherwise a queue of continuous tasks starves the
-- preparation job. BROWSE and MKDIR touch only the source tree, never the runtime, so they are never
-- fenced and never wait for idle. 'REQUESTED' is deliberately outside the fence so an accepted
-- request only fences once the Runner has actually begun to wait.
--
-- Deliberately no V8 gap fill, no outOfOrder, no repair.

create table project_operations (
    operation_id uuid primary key,
    actor_id uuid not null,
    kind varchar(24) not null check (kind in ('BROWSE','MKDIR','PROVISION','BIND_AGENT')),
    -- the exact registered agent the copy is prepared for; null for the agent-free BROWSE/MKDIR verbs.
    agent_id uuid,
    state_namespace_id uuid,
    template_id varchar(200),
    -- logical root id from the server-configured allowlist; the client never sends an absolute host path.
    root_id varchar(64),
    relative_path varchar(1024),
    project_name varchar(200),
    -- pre-generated in the accept transaction so a retry reuses the exact same identity. For PROVISION
    -- these rows do not exist yet: the workspace/copy are only written once the helper confirms the
    -- copy, which is why workspace_copy_id carries no foreign key here.
    workspace_id uuid,
    workspace_copy_id uuid,
    -- set only after physical availability is confirmed and the single session is created.
    session_id uuid,
    -- bounded kind-specific input (browse cursor, folder name) and output (listing, created path).
    packet jsonb not null default '{}'::jsonb check (
        jsonb_typeof(packet) = 'object' and octet_length(packet::text) <= 4096
    ),
    result jsonb not null default '{}'::jsonb check (
        jsonb_typeof(result) = 'object' and octet_length(result::text) <= 4096
    ),
    idempotency_key varchar(200) not null check (length(trim(idempotency_key)) > 0),
    payload_hash char(64) not null,
    status varchar(24) not null default 'REQUESTED' check (
        status in ('REQUESTED','WAITING_FOR_IDLE','RUNNING','VERIFYING','SUCCEEDED','FAILED')
    ),
    -- human-readable sub-stage inside RUNNING/VERIFYING; never used for control flow.
    stage varchar(32),
    claim_token uuid,
    claimed_at timestamptz,
    deadline_at timestamptz,
    error_code varchar(64),
    message varchar(512),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    -- derived fence flag: only an agent verb that is genuinely holding the single global slot.
    fenced boolean generated always as (
        status in ('WAITING_FOR_IDLE','RUNNING','VERIFYING') and kind in ('PROVISION','BIND_AGENT')
    ) stored,
    constraint project_operations_idem unique (actor_id, idempotency_key),
    constraint project_operations_claim_shape check (
        (status = 'RUNNING' and claim_token is not null)
        or (status <> 'RUNNING' and claim_token is null)
    ),
    constraint project_operations_kind_shape check (
        (kind in ('BROWSE','MKDIR')
            and agent_id is null and state_namespace_id is null and template_id is null
            and root_id is not null and relative_path is not null)
        or (kind = 'PROVISION'
            and agent_id is not null and state_namespace_id is not null and template_id is not null
            and root_id is not null and relative_path is not null and project_name is not null
            and workspace_id is not null and workspace_copy_id is not null)
        or (kind = 'BIND_AGENT'
            and agent_id is not null and state_namespace_id is not null and template_id is not null
            and workspace_copy_id is not null)
    ),
    constraint project_operations_name_length check (
        project_name is null or (length(trim(project_name)) > 0 and length(project_name) <= 200)
    ),
    constraint project_operations_stage_length check (stage is null or length(trim(stage)) > 0),
    constraint project_operations_message_length check (message is null or length(trim(message)) > 0),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id)
);

-- Queued work is claimed oldest-first; the running set stays tiny because every verb is one-at-a-time.
create index project_operations_queue on project_operations(status, created_at, operation_id);

-- At most one fencing operation may exist at any time. Physical preparation needs the whole runtime
-- idle, so a second concurrent agent verb must be rejected instead of blindly sharing the slot.
create unique index project_operations_fence on project_operations(fenced) where fenced;
