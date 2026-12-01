-- Logical installation identity, scoped to this database. Device identity remains a separate Host gate.
create table wf_host_installation (
    singleton boolean primary key default true check (singleton),
    host_id uuid not null unique,
    created_at timestamptz not null default now()
);
insert into wf_host_installation(singleton, host_id) values (true, gen_random_uuid());
create trigger wf_host_installation_immutable before update or delete on wf_host_installation
    for each row execute function wf_immutable_message_fact();

-- A title belongs to each workflow, including a successor reusing an existing goal.
alter table wf_workflow add column title text check (title is null or length(btrim(title)) > 0);
alter table wf_workflow add column control_seq bigint not null default 0 check (control_seq >= 0);

-- A create request has no acceptance-reference field. Drafts with an unresolved reference
-- cannot be made runnable by calling a lower-level repository transition directly.
create function wf_goal_acceptance_before_ready() returns trigger language plpgsql as $$
begin
    if new.lifecycle in ('READY','ACTIVE') and exists (
        select 1 from wf_goal_lineage g where g.goal_id=new.goal_id
            and g.acceptance_reference like 'pending:goal-acceptance:%'
    ) then
        raise exception 'goal acceptance reference is unresolved' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_goal_acceptance_before_ready before insert or update of lifecycle on wf_workflow
    for each row execute function wf_goal_acceptance_before_ready();

alter table wf_outbox drop constraint wf_outbox_effect_kind_check;
alter table wf_outbox add constraint wf_outbox_effect_kind_check
    check (effect_kind in ('ELIGIBILITY','WORKFLOW_INITIALIZED'));

-- The persisted request is an internal audit event, not an ENTITY_UPSERTED projection and
-- not proof that a pause, resume, native stop, or cancellation has happened.
create table wf_control_event (
    event_id uuid primary key,
    workflow_id uuid not null,
    project_id uuid not null,
    actor_id uuid not null,
    command_id uuid not null,
    command_type text not null check (command_type in ('PAUSE_DISPATCH','RESUME_DISPATCH','CANCEL_WORKFLOW')),
    control_seq bigint not null check (control_seq > 0),
    reason text not null check (length(reason) between 1 and 4096),
    created_at timestamptz not null,
    unique(event_id,workflow_id),
    unique(workflow_id,control_seq),
    unique(actor_id,project_id,workflow_id,command_id),
    foreign key(actor_id,project_id,workflow_id,command_id)
        references wf_command_inbox(actor_id,project_id,workflow_id,command_id)
);
create table wf_control_outbox (
    effect_id uuid primary key,
    event_id uuid not null unique,
    workflow_id uuid not null references wf_workflow(workflow_id),
    state text not null default 'PENDING' check (state in ('PENDING','CONSUMED')),
    created_at timestamptz not null,
    foreign key(event_id,workflow_id) references wf_control_event(event_id,workflow_id)
);
create index wf_control_outbox_pending on wf_control_outbox(created_at,effect_id) where state='PENDING';
create table wf_control_consumer_inbox (
    consumer_id text not null,
    effect_id uuid not null references wf_control_outbox(effect_id),
    consumed_at timestamptz not null default now(),
    primary key(consumer_id,effect_id)
);
create trigger wf_control_event_immutable before update or delete on wf_control_event
    for each row execute function wf_immutable_message_fact();
create function wf_control_outbox_no_reopen() returns trigger language plpgsql as $$
begin
    if new.effect_id <> old.effect_id or new.event_id <> old.event_id or new.workflow_id <> old.workflow_id
       or (old.state='CONSUMED' and new.state <> old.state) then
        raise exception 'control outbox identity or consumed state cannot be reset' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_control_outbox_immutable before update on wf_control_outbox
    for each row execute function wf_control_outbox_no_reopen();
