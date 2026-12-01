-- Legacy history archive (SOP T3.1).
--
-- Two histories, two owners. The live tables (V19/V20) hold what the new core runs; these tables hold
-- what the old platform *did*, imported once from an offline bundle and never written by the execution
-- core. An archive row is evidence, not state: nothing here is scheduled, retried, resumed or handed to a
-- driver. That is why there is no `state`, no `revision`, no lease and no native session to reopen --
-- `native_session_ref` exists only so a reader can see what the old session was, never so a new run can
-- continue it.
--
-- Ids are the legacy ids on purpose (copy -> project, session -> conversation, task -> run, request ->
-- decision, artifact -> attachment). The design already says an old copyId keeps being the projectId, so
-- a later reader can join an archived conversation to a real directory without a mapping table.
--
-- `*_raw` columns are not redundancy: the archive vocabulary is closed, the legacy one was not, so every
-- mapped column keeps the literal it came from. An unmappable value becomes UNKNOWN and the raw value
-- stays next to it -- that is the whole "不可映射状态保留 UNKNOWN 并记录原值" requirement, in DDL.

create table archive_import (
    import_id uuid primary key,
    -- Content-addressed identity of the bundle: the same export imported twice is one import, not two.
    source_export_id char(64) not null,
    source_description text not null,
    bundle_format integer not null,
    exported_at timestamptz,
    imported_at timestamptz not null default now(),
    -- Per-entity counts plus the unmapped values met during the import; the rehearsal report reads this.
    counts jsonb not null default '{}'::jsonb,
    constraint archive_import_source unique (source_export_id),
    constraint archive_import_export_id_shape check (source_export_id ~ '^[0-9a-f]{64}$'),
    constraint archive_import_format_known check (bundle_format = 1),
    constraint archive_import_source_present check (length(btrim(source_description)) > 0)
);

create table archive_project (
    project_id uuid primary key,
    import_id uuid not null references archive_import(import_id),
    name varchar(200) not null,
    -- The legacy registration path. A logical identifier only: the files are whatever the bundle copied.
    registered_path varchar(4096),
    -- FILES_PRESENT / FILES_MISSING / UNKNOWN; the legacy copy status is kept verbatim beside it.
    copy_state varchar(20) not null,
    copy_state_raw varchar(40),
    -- Name of the directory inside the bundle, null when the bundle carried no files for this project.
    directory_name varchar(200),
    file_count integer not null default 0,
    symlink_count integer not null default 0,
    git_head varchar(200),
    git_status_sha256 char(64),
    imported_at timestamptz not null default now(),
    constraint archive_project_state_vocabulary check (copy_state in ('FILES_PRESENT', 'FILES_MISSING', 'UNKNOWN')),
    constraint archive_project_name_present check (length(btrim(name)) > 0),
    constraint archive_project_counts_non_negative check (file_count >= 0 and symlink_count >= 0),
    constraint archive_project_status_sha256_shape check (git_status_sha256 is null or git_status_sha256 ~ '^[0-9a-f]{64}$')
);

create table archive_conversation (
    conversation_id uuid primary key,
    import_id uuid not null references archive_import(import_id),
    project_id uuid not null references archive_project(project_id),
    title varchar(400) not null,
    -- Legacy agent template and model: what answered, in the old vocabulary.
    agent_id varchar(200),
    model varchar(200),
    native_session_ref text,
    created_at timestamptz,
    last_used_at timestamptz,
    run_count integer not null default 0,
    imported_at timestamptz not null default now(),
    constraint archive_conversation_title_present check (length(btrim(title)) > 0),
    constraint archive_conversation_run_count_non_negative check (run_count >= 0)
);

create table archive_run (
    run_id uuid primary key,
    import_id uuid not null references archive_import(import_id),
    conversation_id uuid not null references archive_conversation(conversation_id),
    -- Position inside the conversation, taken from the legacy creation order at export time.
    ordinal integer not null,
    user_text text not null,
    -- COMPLETED / FAILED / CANCELLED / INTERRUPTED / UNKNOWN. A legacy state without a settled outcome
    -- (queued/running/...) maps to UNKNOWN: "result unconfirmed at migration" is a fact, and inventing
    -- INTERRUPTED for it would claim the old platform stopped it whereas it may simply never have run.
    result varchar(20) not null,
    result_raw varchar(40) not null,
    may_write boolean,
    created_at timestamptz,
    constraint archive_run_result_vocabulary check (
        result in ('COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED', 'UNKNOWN')),
    constraint archive_run_user_text_present check (length(btrim(user_text)) > 0),
    constraint archive_run_conversation_ordinal unique (conversation_id, ordinal)
);
create index archive_run_conversation_page on archive_run (conversation_id, ordinal);

create table archive_message (
    message_id uuid primary key,
    run_id uuid not null references archive_run(run_id),
    ordinal integer not null,
    role varchar(10) not null,
    -- stdout/stderr for an agent row; null for the user's own text.
    stream varchar(16),
    body text not null,
    body_bytes integer not null,
    -- COMPLETE / INCOMPLETE / GAP / TOO_LARGE / UNKNOWN. Independently of `archive_run.result`: a run can
    -- have ended and still have lost text.
    completeness varchar(16) not null,
    completeness_raw varchar(24),
    -- Where the row came from: the legacy message id, or 'task.text' for the user's ask.
    source_ref varchar(300),
    constraint archive_message_role_vocabulary check (role in ('USER', 'AGENT')),
    constraint archive_message_completeness_vocabulary check (
        completeness in ('COMPLETE', 'INCOMPLETE', 'GAP', 'TOO_LARGE', 'UNKNOWN')),
    constraint archive_message_run_ordinal unique (run_id, ordinal),
    constraint archive_message_body_bytes_consistent check (body_bytes = octet_length(body)),
    constraint archive_message_stream_only_for_agent check (role = 'AGENT' or stream is null)
);
create index archive_message_run_page on archive_message (run_id, ordinal);

create table archive_decision (
    decision_id uuid primary key,
    run_id uuid not null references archive_run(run_id),
    kind varchar(200) not null,
    question text not null,
    options jsonb not null default '[]'::jsonb,
    answer jsonb,
    -- ANSWERED / PENDING / EXPIRED / UNSUPPORTED / UNKNOWN.
    state varchar(20) not null,
    state_raw varchar(24) not null,
    -- The legacy payload verbatim: the derived question/options above are for reading, this is the source.
    payload jsonb not null,
    requested_at timestamptz,
    constraint archive_decision_state_vocabulary check (
        state in ('ANSWERED', 'PENDING', 'EXPIRED', 'UNSUPPORTED', 'UNKNOWN')),
    constraint archive_decision_kind_present check (length(btrim(kind)) > 0),
    -- An answer and a state that says it was given are one fact.
    constraint archive_decision_answer_state check ((answer is null) = (state <> 'ANSWERED'))
);

create table archive_attachment (
    attachment_id uuid primary key,
    run_id uuid not null references archive_run(run_id),
    ordinal integer not null,
    storage_key varchar(4096) not null,
    file_name varchar(400),
    mime varchar(200),
    size_bytes bigint,
    -- False when the bundle could not carry the bytes (they lived in artifact storage, not the project
    -- directory). A reference without bytes is still worth keeping: it says what the run was given.
    available boolean not null,
    constraint archive_attachment_run_ordinal unique (run_id, ordinal),
    constraint archive_attachment_storage_key_present check (length(btrim(storage_key)) > 0),
    constraint archive_attachment_size_non_negative check (size_bytes is null or size_bytes >= 0)
);
