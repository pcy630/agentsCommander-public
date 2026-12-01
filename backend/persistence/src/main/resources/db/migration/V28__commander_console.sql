-- Commander console (2026-10-23 defects 2/3/5). Forward-only like every migration before it: all four
-- changes are additive, so the previous jar keeps running against this schema and a rollback is a jar swap.
--
-- Nothing is dropped or renamed here. The V1 `sessions`/`tasks` tables and V16's `session_title()` are still
-- referenced by the legacy archive path, so this migration must not reuse either name.

-- Defect 2: a conversation is titled by its first accepted message.
-- PLACEHOLDER = nobody has named it yet (the console shows 新会话), AUTO = the first message did,
-- MANUAL = a person renamed it. The vocabulary is the one V16 already used for `sessions.title_source`.
alter table conversation add column title_source varchar(12) not null default 'PLACEHOLDER';
alter table conversation add constraint conversation_title_source_vocabulary
    check (title_source in ('PLACEHOLDER', 'AUTO', 'MANUAL'));
-- Existing rows already have a name — either the one they were created with or a real project name — so
-- they are treated as named. Without this, the next message in an old conversation would rename it.
update conversation set title_source = 'AUTO' where title_source = 'PLACEHOLDER';

-- Defect 3: the conversation's own execution default. Null means "the CLI's own default", exactly like
-- task_run.frozen_selection: a submit freezes the resolved value, and the dispatcher never reads these.
alter table conversation add column model_id varchar(200);
alter table conversation add column thought_level varchar(40);

-- Defect 5b: pinned projects. The timestamp, not a boolean, so the pinned block has a stable order.
alter table project add column pinned_at timestamptz;
create index project_pinned on project (pinned_at desc nulls last) where pinned_at is not null;

-- Defect 3: what a provider's own protocol said its models and options are. One row per provider, replaced
-- on every observation, because this is measured state and not a catalogue anybody maintains by hand.
create table provider_model_catalog (
    provider_id varchar(100) primary key,
    cli_version varchar(200),
    -- Which native answer produced the row: a session receipt (ACP configOptions) or model/list (Codex).
    source varchar(20) not null,
    catalog jsonb not null,
    observed_at timestamptz not null default now(),
    constraint provider_model_catalog_source_vocabulary check (source in ('session', 'model-list')),
    constraint provider_model_catalog_object check (jsonb_typeof(catalog) = 'object')
);
