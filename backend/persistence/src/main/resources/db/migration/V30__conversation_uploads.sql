-- Conversation attachment uploads (production issue 3).
--
-- Forward-only and additive: every new column is nullable, every new constraint either widens an
-- existing rule or applies to rows the previous jar never wrote, so the previous jar keeps running
-- against this schema. Rollback is a jar swap, not a schema downgrade.
--
-- storage_key is a server-generated absolute path. It never leaves the server: the API exposes only
-- attachment_id, the display file name and metadata, so a client can never name a path to read or
-- overwrite.

-- One row per uploaded file, before any run exists. A draft that is never sent expires; a draft that
-- is bound to a run is kept with the conversation and is not collected by the draft sweep.
create table attachment_upload (
    upload_id uuid primary key,
    conversation_id uuid not null,
    actor_id varchar(200) not null,
    file_name varchar(400) not null,
    mime varchar(200) not null,
    kind varchar(16) not null,
    size_bytes bigint not null,
    sha256 varchar(64) not null,
    storage_key varchar(4096) not null,
    status varchar(16) not null default 'UPLOADING',
    -- When the row last changed state. A DELETING row that stops moving (the process died between the
    -- claim and its tombstone) is found by age and finished by the sweep; without this column it would
    -- stay DELETING forever and keep its quota.
    status_changed_at timestamptz not null default now(),
    idempotency_key varchar(200) not null,
    bound_run_id uuid,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null,
    constraint attachment_upload_conversation_fk foreign key (conversation_id)
        references conversation(conversation_id) on delete cascade,
    constraint attachment_upload_run_fk foreign key (bound_run_id)
        references task_run(run_id) on delete set null,
    constraint attachment_upload_status_vocabulary
        check (status in ('UPLOADING','READY','FAILED','DELETING','DELETED')),
    constraint attachment_upload_kind_vocabulary check (kind in ('image','file','archive')),
    constraint attachment_upload_size_range check (size_bytes >= 0 and size_bytes <= 10485760),
    constraint attachment_upload_file_name_present check (length(btrim(file_name)) > 0),
    constraint attachment_upload_storage_key_present check (length(btrim(storage_key)) > 0),
    constraint attachment_upload_sha256_length check (length(sha256) = 64),
    constraint attachment_upload_key_unique unique (conversation_id, idempotency_key)
);
create index attachment_upload_drafts_idx on attachment_upload(status, expires_at);
create index attachment_upload_conversation_idx on attachment_upload(conversation_id);

-- The sent-message row points at the upload it was copied from. Both null and unique-with-nullable
-- are deliberate: an attachment written by the old path carries no upload, and several NULLs must not
-- collide on (run_id, upload_id).
alter table attachment add column upload_id uuid;
alter table attachment add constraint attachment_upload_fk
    foreign key (upload_id) references attachment_upload(upload_id);
alter table attachment add constraint attachment_upload_unique unique (run_id, upload_id);

-- An attachment-only turn has no user text. "text or attachments" is enforced inside the admission
-- transaction, where both facts are visible; the old blanket check cannot see attachments.
alter table task_run drop constraint task_run_user_text_present;
alter table task_run add constraint task_run_user_text_present
    check (user_text is not null and length(user_text) <= 65536);
