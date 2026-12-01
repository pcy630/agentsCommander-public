-- New execution core (SOP T1.2). Forward-only: there is no down migration, rollback is a backup
-- restore. Ownership is deliberately flat: one project row is one real directory, one conversation
-- belongs to exactly one project, one task_run is one user message. Nothing here mentions a container,
-- a template, a runtime lease or an epoch -- that whole vocabulary is what this refactor deletes.
--
-- Constraint names are explicit so the refactor gate and the release preflight can assert them by name.

create table project (
    project_id uuid primary key,
    name varchar(200) not null,
    canonical_directory varchar(4096) not null,
    origin varchar(4096),
    default_provider_id varchar(100),
    default_model_id varchar(200),
    -- Allocates the project-scoped FIFO number. A row update takes a row lock, so two concurrent
    -- submits for the same project are serialized by the database instead of racing on max()+1.
    next_admission_seq bigint not null default 1,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint project_name_present check (length(btrim(name)) > 0),
    constraint project_admission_seq_positive check (next_admission_seq > 0),
    constraint project_directory_present check (length(btrim(canonical_directory)) > 0),
    -- The real canonical path is the only directory authority. A second registration of the same
    -- worktree under an alias would let two runs write the same files concurrently.
    constraint project_directory_identity unique (canonical_directory)
);

create table conversation (
    conversation_id uuid primary key,
    project_id uuid not null,
    provider_id varchar(100) not null,
    title varchar(400) not null,
    -- Native ids keep their JSON type: numeric 0 is not the string "0".
    native_session_ref jsonb,
    recovery_config jsonb,
    archived boolean not null default false,
    -- Same reason as project.next_admission_seq: the timeline position is allocated by a row update.
    next_message_ordinal bigint not null default 0,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint conversation_project_fk foreign key (project_id) references project(project_id) on delete cascade,
    constraint conversation_provider_present check (length(btrim(provider_id)) > 0),
    constraint conversation_title_present check (length(btrim(title)) > 0),
    constraint conversation_message_ordinal_non_negative check (next_message_ordinal >= 0)
);
create index conversation_project_page on conversation (project_id, created_at desc, conversation_id);

create table task_run (
    run_id uuid primary key,
    project_id uuid not null,
    conversation_id uuid not null,
    admission_seq bigint not null,
    idempotency_key varchar(200) not null,
    user_text text not null,
    frozen_selection jsonb not null default '{}'::jsonb,
    -- The five user-visible phases; success/failure/cancel/interrupt is end_reason, not another state.
    state varchar(20) not null default 'QUEUED',
    end_reason varchar(40),
    native_outcome varchar(40),
    delivery_evidence jsonb,
    -- Derived from run_id and written before launch; never reused for a second run.
    unit_name varchar(200) not null,
    native_session_ref jsonb,
    revision bigint not null default 0,
    -- The three output-integrity facts. They are three columns on purpose: "text is missing" and
    -- "the run failed" are independent, and only these three may raise GAP.
    output_truncated boolean not null default false,
    output_clean_eof boolean not null default false,
    output_dropped_frames bigint not null default 0,
    output_complete boolean not null default true,
    started_at timestamptz,
    stop_requested_at timestamptz,
    stopped_at timestamptz,
    ended_at timestamptz,
    created_at timestamptz not null default now(),
    constraint task_run_project_fk foreign key (project_id) references project(project_id),
    constraint task_run_conversation_fk foreign key (conversation_id) references conversation(conversation_id),
    constraint task_run_admission_positive check (admission_seq > 0),
    constraint task_run_revision_non_negative check (revision >= 0),
    constraint task_run_dropped_frames_non_negative check (output_dropped_frames >= 0),
    constraint task_run_user_text_present check (length(btrim(user_text)) > 0),
    constraint task_run_idempotency_present check (length(btrim(idempotency_key)) > 0),
    constraint task_run_state_vocabulary check (state in ('QUEUED', 'RUNNING', 'WAITING', 'STOPPING', 'ENDED')),
    -- project-scoped FIFO: the queue order the scheduler must follow
    constraint task_run_project_admission unique (project_id, admission_seq),
    -- a retried submit never creates a second run
    constraint task_run_idempotency unique (idempotency_key),
    -- a unit is never reused, so a stale systemd unit can never be mistaken for this run
    constraint task_run_unit_name unique (unit_name),
    -- Nine-value close vocabulary; the literal order mirrors domain.RunEndReason and
    -- RunEndReasonVocabularyTest fails if the two ever drift.
    constraint task_run_end_reason_vocabulary check (end_reason is null or end_reason in (
        'COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED', 'CRASHED', 'OUTPUT_LOST',
        'CONFIG_MISMATCH', 'UNSUPPORTED', 'UNKNOWN')),
    -- Biconditional: a terminal row must carry an end reason, a non-terminal row must carry none.
    constraint task_run_terminal_end_reason check (
        (state = 'ENDED' and end_reason is not null) or (state <> 'ENDED' and end_reason is null)),
    -- GAP (output_complete = false) may only be caused by the three named facts.
    constraint task_run_gap_source check (
        output_complete or output_truncated or output_clean_eof or output_dropped_frames > 0)
);
create index task_run_waiting on task_run (project_id, admission_seq) where state = 'QUEUED';
create index task_run_conversation_page on task_run (conversation_id, admission_seq desc);

create table decision (
    decision_id uuid primary key,
    run_id uuid not null,
    -- Typed native reference. The hash is taken over the canonical JSON so a numeric 0 and a string
    -- "0" stay two distinct decisions.
    native_ref jsonb not null,
    native_ref_hash char(64) not null,
    kind varchar(40) not null,
    question text not null,
    options jsonb not null default '[]'::jsonb,
    answer jsonb,
    -- delivery_state is the only idempotency lever: QUEUED -> SENDING has exactly one winner.
    delivery_state varchar(20) not null default 'QUEUED',
    requested_at timestamptz not null default now(),
    answered_at timestamptz,
    constraint decision_run_fk foreign key (run_id) references task_run(run_id) on delete cascade,
    constraint decision_run_native_ref unique (run_id, native_ref_hash),
    constraint decision_hash_shape check (native_ref_hash::text ~ '^[0-9a-f]{64}$'),
    constraint decision_question_present check (length(btrim(question)) > 0),
    constraint decision_state_vocabulary check (
        delivery_state in ('QUEUED', 'SENDING', 'DELIVERED', 'EXPIRED', 'UNSUPPORTED')),
    -- An answer and the moment it arrived are one fact.
    constraint decision_answer_answered_at check ((answer is null) = (answered_at is null))
);
create index decision_pending on decision (run_id) where delivery_state in ('QUEUED', 'SENDING');

create table attachment (
    attachment_id uuid primary key,
    run_id uuid not null,
    ordinal integer not null,
    storage_key varchar(4096) not null,
    file_name varchar(400) not null,
    mime varchar(200) not null,
    size_bytes bigint not null,
    created_at timestamptz not null default now(),
    constraint attachment_run_fk foreign key (run_id) references task_run(run_id) on delete cascade,
    constraint attachment_run_ordinal unique (run_id, ordinal),
    constraint attachment_ordinal_non_negative check (ordinal >= 0),
    constraint attachment_size_non_negative check (size_bytes >= 0),
    constraint attachment_storage_key_present check (length(btrim(storage_key)) > 0)
);

create table import_operation (
    operation_id uuid primary key,
    idempotency_key varchar(200) not null,
    -- Allocated before the project row exists, so this one column carries no foreign key: the project
    -- is written only after the clone succeeded and the directory was renamed into place.
    project_id uuid not null,
    source_url varchar(4096) not null,
    branch varchar(200),
    target_directory varchar(4096) not null,
    -- Every attempt gets its own directory; a leftover directory is never reused.
    attempt_directory varchar(4096) not null,
    stage varchar(20) not null default 'REQUESTED',
    failure_code varchar(80),
    failure_detail text,
    conversation_id uuid,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint import_operation_conversation_fk foreign key (conversation_id) references conversation(conversation_id),
    constraint import_operation_idempotency unique (idempotency_key),
    constraint import_operation_stage_vocabulary check (
        stage in ('REQUESTED', 'CLONING', 'CLONED', 'REGISTERED', 'FAILED')),
    constraint import_operation_source_present check (length(btrim(source_url)) > 0),
    -- A failure code exists exactly when the operation failed; a resumed operation clears it.
    constraint import_operation_failure_only_when_failed check ((stage = 'FAILED') = (failure_code is not null))
);
