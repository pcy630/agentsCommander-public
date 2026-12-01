-- V17: separate capability semantics and reserve the server configuration-catalog lifecycle (T4).
--
-- V12 stored one opaque status next to three independent facts, and the read model aged every stored
-- status into STALE after 30 minutes. That made an UNKNOWN/UNAVAILABLE measurement look sendable again
-- merely because time passed. This migration adds the separated, durable facts (catalog completeness,
-- default resolution, connection verification, a per-model proof list and a bounded reason code) so one
-- unknown cannot overwrite everything that was measured, and so freshness is computed from the evidence
-- instant instead of being written as a state.
--
-- It also reserves the T4 structures on purpose (migrations are immutable after the first release): the
-- controlled configuration-source registry, the frozen discovered-catalog revisions keyed by exact tuple
-- and configuration revision, and the native runtime/epoch-bound availability measurement. A later T4
-- implementation populates these tables; it is never allowed to invent a second discovery store.
--
-- Deliberately no V8 gap fill, no outOfOrder, no repair.

-- 1. Separated capability facts on the single latest snapshot row.
alter table agent_capabilities
    add column catalog_status varchar(16) not null default 'UNKNOWN'
        check (catalog_status in ('READY','EMPTY','UNAVAILABLE','UNKNOWN')),
    add column default_resolution varchar(16) not null default 'UNSET'
        check (default_resolution in ('RESOLVED','UNSET','INVALID','AMBIGUOUS')),
    add column connection_status varchar(16) not null default 'UNKNOWN'
        check (connection_status in ('VERIFIED','UNKNOWN','UNAVAILABLE')),
    add column reason_code varchar(64),
    -- Bounded per-model connection evidence: [{modelId, observedAt}]. Empty means "no model proven".
    add column verified_models jsonb not null default '[]'::jsonb check (
        jsonb_typeof(verified_models) = 'array'
        and jsonb_array_length(verified_models) <= 64
        and octet_length(verified_models::text) <= 8192
    ),
    add constraint agent_capabilities_reason_code check (
        reason_code is null or reason_code ~ '^[a-z][a-z0-9_]{2,63}$'
    );

-- Conservative legacy migration. The old rows never stored a per-model connection proof, and the old
-- read model could re-label UNKNOWN/UNAVAILABLE as STALE. Keep the measured catalog facts, but drop the
-- legacy opaque status back to "insufficient evidence, re-verify": no legacy model is promoted to
-- VERIFIED, and a READY/STALE row is no longer sendable until a real probe proves its model again.
update agent_capabilities set
    catalog_status = case when jsonb_array_length(models) > 0 then 'READY' else 'EMPTY' end,
    default_resolution = case when default_model_id is null then 'UNSET' else 'RESOLVED' end,
    connection_status = 'UNKNOWN',
    reason_code = 'reverify_required',
    verified_models = '[]'::jsonb,
    status = case when status in ('READY','STALE') then 'UNKNOWN' else status end;

-- 2. The operation queue gains the explicitly selected model a connection check proves, and the T4
--    session-scoped discovery operation type on the same durable queue/lease basis (no second queue).
alter table agent_operations
    add column requested_model_id varchar(200),
    add column session_id uuid,
    add constraint agent_operations_requested_model check (
        requested_model_id is null
        or (length(trim(requested_model_id)) > 0 and length(requested_model_id) <= 200)
    ),
    add constraint agent_operations_requested_model_scope check (
        operation = 'CONNECTION_CHECK' or requested_model_id is null
    ),
    add constraint agent_operations_session_scope check (
        operation = 'PROMPT_CATALOG_REFRESH' or session_id is null
    );

alter table agent_operations drop constraint agent_operations_operation_check;
alter table agent_operations add constraint agent_operations_operation_check
    check (operation in ('CAPABILITY_REFRESH','CONNECTION_CHECK','PROMPT_CATALOG_REFRESH'));

-- 3. T4 reservation: controlled configuration sources. A source is one server-side Skill/MCP source
--    registered for exactly one Agent (T0 inventory); nothing is imported implicitly from a host HOME.
create table runtime_configuration_sources (
    source_id uuid primary key,
    actor_id uuid not null,
    agent_id uuid not null,
    state_namespace_id uuid not null,
    category varchar(16) not null check (category in ('SKILL','MCP')),
    scope varchar(32) not null check (scope in ('SYSTEM','USER','PROJECT','PLUGIN')),
    name varchar(200) not null check (length(trim(name)) > 0),
    display_name varchar(200),
    description varchar(1000),
    -- Controlled, non-secret source identity; never a credential, environment value or full command.
    source_key varchar(200) not null check (length(trim(source_key)) > 0),
    enabled boolean not null default true,
    -- Bounded native metadata safe for projection (names/scopes/status references only).
    native_metadata jsonb not null default '{}'::jsonb check (
        jsonb_typeof(native_metadata) = 'object' and octet_length(native_metadata::text) <= 8192
    ),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint runtime_configuration_sources_identity unique (agent_id, category, scope, name),
    constraint runtime_configuration_sources_key unique (agent_id, source_key),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id)
);

-- 4. T4 reservation: one frozen discovered catalog per exact tuple + configuration revision. The
--    configuration revision is a digest of the registered sources, so a source change invalidates the
--    old catalog instead of silently relabeling it. Native connection state is deliberately not stored
--    here: it varies per runtime generation and lives in the availability table below.
create table runtime_catalog_revisions (
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    template_id varchar(200) not null,
    configuration_revision char(64) not null check (configuration_revision ~ '^[0-9a-f]{64}$'),
    status varchar(16) not null check (status in ('READY','EMPTY','UNKNOWN','UNAVAILABLE')),
    sources_digest char(64) not null check (sources_digest ~ '^[0-9a-f]{64}$'),
    native_capture_version varchar(64),
    -- Bounded projection of the discovered entries (name/description/scope/configured only).
    entries jsonb not null default '[]'::jsonb check (
        jsonb_typeof(entries) = 'array'
        and jsonb_array_length(entries) <= 512
        and octet_length(entries::text) <= 131072
    ),
    discovered_at timestamptz not null,
    created_at timestamptz not null default now(),
    primary key (actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id, configuration_revision),
    foreign key (agent_id, actor_id, state_namespace_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
create index runtime_catalog_revisions_latest on runtime_catalog_revisions(
    actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id, discovered_at desc);

-- 5. T4 reservation: native runtime/epoch-bound availability of one configured entry. It never rewrites
--    the frozen revision: a stopped runtime simply stops proving CONNECTED.
create table runtime_catalog_availability (
    actor_id uuid not null,
    agent_id uuid not null,
    workspace_copy_id uuid not null,
    state_namespace_id uuid not null,
    template_id varchar(200) not null,
    configuration_revision char(64) not null,
    entry_category varchar(16) not null check (entry_category in ('SKILL','MCP')),
    entry_name varchar(200) not null check (length(trim(entry_name)) > 0),
    runtime_id uuid not null,
    epoch bigint not null check (epoch > 0),
    status varchar(16) not null check (status in ('CONNECTED','DISCONNECTED','UNSUPPORTED','UNKNOWN')),
    native_metadata jsonb not null default '{}'::jsonb check (
        jsonb_typeof(native_metadata) = 'object' and octet_length(native_metadata::text) <= 4096
    ),
    observed_at timestamptz not null,
    updated_at timestamptz not null default now(),
    primary key (actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id, configuration_revision,
                 entry_category, entry_name),
    foreign key (actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id, configuration_revision)
        references runtime_catalog_revisions(actor_id, agent_id, workspace_copy_id, state_namespace_id, template_id, configuration_revision)
        on delete cascade
);
