-- Event stream and display timeline for the new core (SOP T1.2).
--
-- Event ordering is per run, not global: revision is allocated by RunJournal inside the same
-- transaction that writes the rows, so a committed run owns a gap-free 1..N sequence and a reconnecting
-- reader cannot skip an uncommitted number. A global cross-run cursor is deliberately absent -- the
-- conversation timeline is ordered by message.ordinal, not by event order.

create table event (
    event_id uuid primary key,
    run_id uuid not null,
    revision bigint not null,
    type varchar(60) not null,
    occurred_at timestamptz not null,
    payload jsonb not null,
    constraint event_run_fk foreign key (run_id) references task_run(run_id) on delete cascade,
    constraint event_run_revision unique (run_id, revision),
    constraint event_revision_positive check (revision > 0),
    constraint event_type_present check (length(btrim(type)) > 0),
    -- Same ceiling as adapter_api.AgentSignal.MAX_PAYLOAD_BYTES. A frame above it is dropped by the
    -- executor and counted in task_run.output_dropped_frames; it is never silently truncated here.
    constraint event_payload_bounded check (octet_length(payload::text) <= 32768)
);

create table message (
    message_id uuid primary key,
    conversation_id uuid not null,
    run_id uuid,
    role varchar(20) not null,
    body text not null,
    ordinal bigint not null,
    -- The event revision that produced this message, null for the user's own message (it exists
    -- before any event). Unique per run so replaying a run cannot duplicate the timeline.
    run_revision bigint,
    created_at timestamptz not null default now(),
    constraint message_conversation_fk foreign key (conversation_id) references conversation(conversation_id) on delete cascade,
    constraint message_run_fk foreign key (run_id) references task_run(run_id) on delete cascade,
    constraint message_conversation_ordinal unique (conversation_id, ordinal),
    constraint message_run_revision unique (run_id, run_revision),
    constraint message_ordinal_positive check (ordinal > 0),
    constraint message_role_vocabulary check (role in ('user', 'agent', 'system')),
    constraint message_projection_linked check (run_revision is null or run_id is not null)
);
create index message_conversation_page on message (conversation_id, ordinal desc);
