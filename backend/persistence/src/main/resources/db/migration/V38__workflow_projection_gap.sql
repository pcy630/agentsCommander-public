-- V37 is the already integrated CREATE candidate; it must precede this draft V38.
-- Schema .4 permits a null causationId when an internal state change has no command identity.
-- Freeze existing writers in their known order before seeding either watermark.
lock table wf_budget_scope in share row exclusive mode;
lock table wf_defect_lineage in share row exclusive mode;
lock table wf_event in access exclusive mode;
alter table wf_event alter column causation_id drop not null;

-- A gap is not a public WorkflowEvent. The reader MUST check this table when advancing a
-- cursor and must exclude kinds whose authoritative state cannot be represented yet.
-- Sequence allocation, state mutation and this row share the workflow-locked transaction.
create table wf_projection_gap (
    workflow_id uuid not null references wf_workflow(workflow_id),
    workflow_seq bigint not null check (workflow_seq > 0),
    entity_kind text not null check (entity_kind in ('WORKFLOW','TASK','ATTEMPT','TURN','PROFILE','BINDING','DEFECT')),
    entity_id uuid not null,
    reason_code text not null check (length(reason_code) between 1 and 120),
    created_at timestamptz not null,
    primary key (workflow_id, workflow_seq)
);
create trigger wf_projection_gap_immutable before update or delete on wf_projection_gap
    for each row execute function wf_immutable_message_fact();

-- V35's existing root harness/model business constraints remain unchanged. The
-- mapper still accepts any schema-valid persisted legacy value, and nested
-- ProfileFact/evidence strings follow the frozen schema's whitespace rules.

-- A common insertion slot gives event/gap cross-table exclusion even for concurrent SQL.
-- Stop event inserts while installing and seeding the slot, including C2's existing seq=1.
create table wf_projection_slot (
    workflow_id uuid not null,
    workflow_seq bigint not null check (workflow_seq > 0),
    entry_kind text not null check (entry_kind in ('EVENT','GAP')),
    primary key (workflow_id,workflow_seq)
);
insert into wf_projection_slot(workflow_id,workflow_seq,entry_kind)
    select workflow_id,workflow_seq,'EVENT' from wf_event;
create trigger wf_projection_slot_immutable before update or delete on wf_projection_slot
    for each row execute function wf_immutable_message_fact();
create function wf_claim_projection_slot() returns trigger language plpgsql as $$
begin
    insert into wf_projection_slot(workflow_id,workflow_seq,entry_kind)
        values(new.workflow_id,new.workflow_seq,case when tg_table_name='wf_event' then 'EVENT' else 'GAP' end);
    return new;
end $$;
create trigger wf_event_projection_slot before insert on wf_event
    for each row execute function wf_claim_projection_slot();
create trigger wf_gap_projection_slot before insert on wf_projection_gap
    for each row execute function wf_claim_projection_slot();

-- Defect and existing budget facts are shared across workflows. Readers must snapshot this independent
-- goal watermark alongside workflow_seq and invalidate all workflows for that goal on
-- change. Its row is acquired after defect mutation; no writer may acquire a workflow
-- row after taking this watermark. It is not a public WorkflowEvent or a full snapshot.
create table wf_goal_projection_watermark (
    goal_id uuid primary key,
    revision bigint not null check (revision >= 0)
);
insert into wf_goal_projection_watermark(goal_id,revision) select goal_id,0 from wf_goal_lineage;
create function wf_preserve_goal_projection_watermark() returns trigger language plpgsql as $$
begin
    if tg_op='DELETE' or new.goal_id<>old.goal_id or new.revision<=old.revision then
        raise exception 'goal projection watermark cannot be removed or rewound' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_goal_projection_watermark_no_rewind before update or delete on wf_goal_projection_watermark
    for each row execute function wf_preserve_goal_projection_watermark();
create function wf_note_goal_scope_change() returns trigger language plpgsql as $$
declare affected uuid;
begin
    if tg_op='UPDATE' and new is not distinct from old then return new; end if;
    if tg_op='DELETE' then affected:=old.goal_id; else affected:=new.goal_id; end if;
    insert into wf_goal_projection_watermark(goal_id,revision) values (affected,1)
        on conflict(goal_id) do update set revision=wf_goal_projection_watermark.revision+1;
    if tg_op='DELETE' then return old; else return new; end if;
end $$;
create trigger wf_defect_projection_watermark after insert or update or delete on wf_defect_lineage
    for each row execute function wf_note_goal_scope_change();
-- Do not trigger on initial budget INSERT: C2 subsequently inserts its workflow in
-- that transaction. Existing-budget updates take the same terminal watermark lock.
create trigger wf_budget_projection_watermark after update on wf_budget_scope
    for each row execute function wf_note_goal_scope_change();
