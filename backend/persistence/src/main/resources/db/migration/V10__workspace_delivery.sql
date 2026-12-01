-- Fast-launch workspace delivery: owned text artifacts, one read-only inspection queue,
-- bounded diff artifacts, text-attachment pins and physical workspace availability.
-- V10 never repairs or rewrites V1..V7/V9 identity; legacy artifact rows become EXPIRED.
-- Deliberately no V8 gap fill, no outOfOrder, no repair.

-- 1. Artifacts: ownership, purpose, integrity and bounded reservation.
alter table artifacts
    add column workspace_copy_id uuid,
    add column display_name varchar(255),
    add column sha256 char(64),
    add column status varchar(16) not null default 'EXPIRED' check (status in ('DRAFT','READY','EXPIRED')),
    add column purpose varchar(16) check (purpose in ('ATTACHMENT','PREVIEW','EXPORT','DIFF','MESSAGE')),
    add column reserved_bytes bigint not null default 0 check (reserved_bytes >= 0),
    add column created_at timestamptz not null default now(),
    add column expires_at timestamptz,
    add column source_key varchar(512),
    add column creation_token uuid;

-- Every pre-existing row is legacy: keep mime/size/storage_key but never claim READY content.
update artifacts set status = 'EXPIRED', expires_at = now(), created_at = now() where true;

alter table artifacts
    add constraint artifacts_display_name_length check (display_name is null or length(trim(display_name)) > 0),
    add constraint artifacts_source_key_length check (source_key is null or length(source_key) > 0),
    add constraint artifacts_ready_fields check (
        status <> 'READY'
        or (workspace_copy_id is not null and display_name is not null and sha256 is not null
            and purpose is not null and expires_at is not null)
    ),
    add constraint artifacts_copy_owner foreign key (workspace_copy_id, actor_id)
        references workspace_copies(workspace_copy_id, actor_id);

-- Null source keys (legacy rows) stay distinct; only real identity keys deduplicate.
create unique index artifacts_actor_source on artifacts(actor_id, source_key);
create index artifacts_status_expiry on artifacts(status, expires_at);

-- 2. Chunked immutable content. Empty files have zero chunks; no empty chunk is stored.
create table artifact_chunks (
    artifact_id uuid not null,
    ordinal integer not null check (ordinal >= 0),
    bytes bytea not null,
    primary key (artifact_id, ordinal),
    foreign key (artifact_id) references artifacts(artifact_id) on delete cascade,
    check (octet_length(bytes) between 1 and 32768)
);

-- 3. Global capacity rows. Per-actor ceilings are summed under these row locks.
create table artifact_capacity (
    singleton boolean primary key default true check (singleton),
    metadata_count bigint not null default 0 check (metadata_count between 0 and 256),
    reserved_bytes bigint not null default 0 check (reserved_bytes between 0 and 134217728)
);
do $$
declare existing bigint;
begin
    select count(*) into existing from artifacts;
    if existing > 256 then
        raise exception 'artifact metadata over capacity: % legacy rows exceed 256', existing;
    end if;
end $$;
-- Legacy EXPIRED rows have no chunks, so reserved bytes start at zero.
insert into artifact_capacity(singleton, metadata_count, reserved_bytes)
values (true, (select count(*) from artifacts), 0);

-- 4. Upload idempotency receipts. Replay is only guaranteed while the artifact still exists.
create table artifact_upload_receipts (
    actor_id uuid not null,
    idempotency_key varchar(200) not null check (length(trim(idempotency_key)) > 0),
    payload_hash char(64) not null,
    artifact_id uuid not null,
    created_at timestamptz not null default now(),
    primary key (actor_id, idempotency_key),
    foreign key (artifact_id) references artifacts(artifact_id) on delete cascade
);

-- 5. Task attachment manifest is durable history written once by the submit transaction.
alter table tasks add column attachment_manifest jsonb not null default '[]'::jsonb;
alter table tasks add constraint tasks_attachment_manifest_shape check (
    jsonb_typeof(attachment_manifest) = 'array' and jsonb_array_length(attachment_manifest) <= 4
);
-- task_attachments (V1) remains the live content pin; it is deleted after terminal+fence.
-- Artifact metadata is not NULLed on pin release, so the manifest stays the display source.

-- 6. One read-only inspection queue, never mixed with native dispatch or receipts.
create table workspace_inspections (
    inspection_id uuid primary key,
    actor_id uuid not null,
    session_id uuid not null,
    workspace_copy_id uuid not null,
    operation varchar(20) not null check (operation in ('LIST','PREVIEW','EXPORT','DIFF_WORKTREE','DIFF_INDEX')),
    relative_path varchar(1024),
    directory_after varchar(1024),
    idempotency_key varchar(200) not null check (length(trim(idempotency_key)) > 0),
    payload_hash char(64) not null,
    status varchar(16) not null default 'QUEUED' check (status in ('QUEUED','RUNNING','READY','FAILED')),
    claim_token uuid,
    claimed_at timestamptz,
    deadline_at timestamptz,
    result_json jsonb,
    result_bytes bigint not null default 0 check (result_bytes between 0 and 2097152),
    artifact_id uuid,
    error_code varchar(64),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    expires_at timestamptz not null,
    constraint workspace_inspections_idem unique (actor_id, idempotency_key),
    foreign key (session_id, actor_id) references sessions(session_id, actor_id),
    foreign key (workspace_copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
-- No hard FK to artifacts: the job may outlive a GC-collected preview/export artifact (download 410).
create index workspace_inspections_queue on workspace_inspections(status, created_at, inspection_id);
create index workspace_inspections_expiry on workspace_inspections(expires_at);

create table inspection_capacity (
    singleton boolean primary key default true check (singleton),
    metadata_count bigint not null default 0 check (metadata_count between 0 and 256),
    queued_count bigint not null default 0 check (queued_count between 0 and 64),
    running_count bigint not null default 0 check (running_count between 0 and 1),
    result_bytes bigint not null default 0 check (result_bytes between 0 and 33554432)
);
insert into inspection_capacity(singleton) values (true);

-- 7. Physical availability observation. Never stores host paths, credentials or native state.
create table workspace_availability (
    actor_id uuid not null,
    agent_id uuid not null,
    copy_id uuid not null,
    state_id uuid not null,
    physical_status varchar(24) not null check (physical_status in ('AVAILABLE','UNAVAILABLE','UNVERIFIED')),
    observed_at timestamptz not null,
    error_code varchar(64),
    primary key (actor_id, agent_id, copy_id, state_id),
    foreign key (agent_id, actor_id, state_id) references agents(agent_id, actor_id, state_namespace_id),
    foreign key (copy_id, actor_id) references workspace_copies(workspace_copy_id, actor_id)
);
