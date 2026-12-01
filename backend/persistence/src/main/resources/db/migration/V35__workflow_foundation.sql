-- BE-101: separate managed workflow facts. Existing task_run and native semantics are untouched.
create table wf_goal_lineage (
    goal_id uuid primary key,
    project_id uuid not null references project(project_id),
    title text not null check (length(btrim(title)) > 0),
    acceptance_reference text not null check (length(btrim(acceptance_reference)) > 0),
    created_at timestamptz not null default now(),
    unique(goal_id, project_id)
);

create table wf_authorization_grant (
    grant_id uuid primary key,
    project_id uuid not null,
    goal_id uuid not null,
    approved_by text not null check (length(btrim(approved_by)) > 0),
    approved_scope text not null check (length(btrim(approved_scope)) > 0),
    state text not null default 'ACTIVE' check (state in ('ACTIVE', 'REVOKED')),
    created_at timestamptz not null default now(),
    unique(grant_id, goal_id, project_id),
    foreign key(goal_id, project_id) references wf_goal_lineage(goal_id, project_id)
);

create table wf_budget_scope (
    budget_scope_id uuid primary key,
    project_id uuid not null,
    goal_id uuid not null,
    grant_id uuid not null,
    max_calls integer not null check (max_calls >= 0),
    max_attempts integer not null check (max_attempts >= 0),
    max_tasks integer not null check (max_tasks >= 0),
    max_wall_seconds bigint not null check (max_wall_seconds >= 0),
    max_artifact_bytes bigint not null check (max_artifact_bytes >= 0),
    max_context_tokens bigint check (max_context_tokens >= 0),
    max_cost numeric(38,12) check (max_cost >= 0),
    currency text,
    used_calls integer not null default 0 check (used_calls >= 0),
    reserved_calls integer not null default 0 check (reserved_calls >= 0),
    used_attempts integer not null default 0 check (used_attempts >= 0),
    known_cost numeric(38,12) check (known_cost >= 0),
    reserved_cost numeric(38,12) check (reserved_cost >= 0),
    revision bigint not null default 0 check (revision >= 0),
    constraint wf_budget_currency check (max_cost is null or (currency is not null and length(btrim(currency)) > 0)),
    constraint wf_budget_call_limit check (used_calls::bigint + reserved_calls <= max_calls),
    constraint wf_budget_attempt_limit check (used_attempts <= max_attempts),
    unique(budget_scope_id, grant_id, goal_id, project_id),
    foreign key(grant_id, goal_id, project_id) references wf_authorization_grant(grant_id, goal_id, project_id)
);

create table wf_defect_lineage (
    defect_id uuid primary key,
    project_id uuid not null,
    goal_id uuid not null,
    fingerprint text not null check (length(btrim(fingerprint)) > 0),
    root_work_package text not null check (length(btrim(root_work_package)) > 0),
    automatic_rework_used integer not null default 0 check (automatic_rework_used between 0 and 2),
    revision bigint not null default 0 check (revision >= 0),
    unique(goal_id, fingerprint),
    unique(defect_id, project_id, goal_id),
    foreign key(goal_id, project_id) references wf_goal_lineage(goal_id, project_id)
);

create function wf_preserve_defect_lineage() returns trigger language plpgsql as $$
begin
    if new.defect_id <> old.defect_id or new.project_id <> old.project_id or new.goal_id <> old.goal_id or new.fingerprint <> old.fingerprint
        or new.root_work_package <> old.root_work_package or new.automatic_rework_used < old.automatic_rework_used or new.revision < old.revision then
        raise exception 'defect lineage identity and used rework cannot be reset' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_defect_no_reset before update on wf_defect_lineage
    for each row execute function wf_preserve_defect_lineage();

create function wf_preserve_budget_history() returns trigger language plpgsql as $$
begin
    if new.budget_scope_id <> old.budget_scope_id or new.project_id <> old.project_id or new.goal_id <> old.goal_id or new.grant_id <> old.grant_id
        or new.used_calls < old.used_calls or new.used_attempts < old.used_attempts
        or new.revision < old.revision
        or (old.known_cost is not null and (new.known_cost is null or new.known_cost < old.known_cost)) then
        raise exception 'budget lineage and usage cannot be reset' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_budget_no_reset before update on wf_budget_scope
    for each row execute function wf_preserve_budget_history();

create function wf_preserve_grant() returns trigger language plpgsql as $$
begin
    if new.grant_id <> old.grant_id or new.project_id <> old.project_id or new.goal_id <> old.goal_id
        or new.approved_by <> old.approved_by or new.approved_scope <> old.approved_scope
        or (old.state = 'REVOKED' and new.state <> old.state) then
        raise exception 'grant identity and revocation are immutable' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_grant_no_reactivation before update on wf_authorization_grant
    for each row execute function wf_preserve_grant();

create table wf_workflow (
    workflow_id uuid primary key,
    project_id uuid not null,
    host_id uuid not null,
    goal_id uuid not null,
    grant_id uuid not null,
    budget_scope_id uuid not null,
    predecessor_id uuid,
    lifecycle text not null check (lifecycle in ('DRAFT','READY','ACTIVE','CANCELLING','ENDED')),
    outcome text check (outcome in ('COMPLETED','FAILED','CANCELLED')),
    phase text not null check (phase in ('PREPARATION','PLANNING','EXECUTION','INTEGRATION','VALIDATION','DELIVERY')),
    recovery text not null check (recovery in ('NONE','RECONCILING','MANUAL_REQUIRED')),
    dispatch_paused boolean not null default false,
    entity_revision bigint not null default 0 check (entity_revision >= 0),
    created_at timestamptz not null default now(),
    check ((lifecycle = 'ENDED') = (outcome is not null)),
    check (predecessor_id is null or predecessor_id <> workflow_id),
    unique(workflow_id, project_id),
    unique(workflow_id, project_id, goal_id),
    unique(workflow_id, project_id, goal_id, grant_id, budget_scope_id),
    foreign key(budget_scope_id, grant_id, goal_id, project_id)
        references wf_budget_scope(budget_scope_id, grant_id, goal_id, project_id),
    -- A successor cannot use a fresh root to erase the predecessor's existing authorization ledger.
    foreign key(predecessor_id, project_id, goal_id, grant_id, budget_scope_id)
        references wf_workflow(workflow_id, project_id, goal_id, grant_id, budget_scope_id)
);

create table wf_profile_snapshot (
    profile_id uuid primary key,
    workflow_id uuid not null references wf_workflow(workflow_id),
    harness text not null check (length(btrim(harness)) > 0),
    harness_version text,
    model text not null check (length(btrim(model)) > 0),
    acceptance_mode text not null check (acceptance_mode in ('TOOL_ACK','BOUNDARY_MANIFEST','RESTRICTED_TWO_TURN')),
    sanitized_facts jsonb not null check (jsonb_typeof(sanitized_facts) = 'object'),
    created_at timestamptz not null default now(),
    unique(profile_id, workflow_id)
);

create table wf_binding (
    binding_id uuid primary key,
    workflow_id uuid not null references wf_workflow(workflow_id),
    actor_id uuid not null,
    profile_id uuid not null,
    role text not null check (role in ('COORDINATOR','DEVELOPER','QA','INTEGRATOR')),
    generation bigint not null check (generation > 0),
    active boolean not null default true,
    unique(binding_id, workflow_id),
    unique(binding_id, workflow_id, role),
    foreign key(profile_id, workflow_id) references wf_profile_snapshot(profile_id, workflow_id)
);
create unique index wf_binding_active_actor_role on wf_binding(workflow_id, actor_id, role) where active;

create function wf_preserve_binding() returns trigger language plpgsql as $$
begin
    if new.binding_id <> old.binding_id or new.workflow_id <> old.workflow_id or new.actor_id <> old.actor_id
        or new.profile_id <> old.profile_id or new.role <> old.role or new.generation < old.generation
        or (not old.active and new.active) then
        raise exception 'binding identity and generation cannot be reset' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_binding_no_reset before update on wf_binding
    for each row execute function wf_preserve_binding();

create table wf_task (
    task_id uuid primary key,
    workflow_id uuid not null,
    project_id uuid not null,
    goal_id uuid not null,
    defect_id uuid,
    assigned_role text not null check (assigned_role in ('COORDINATOR','DEVELOPER','QA','INTEGRATOR')),
    lifecycle text not null check (lifecycle in ('DRAFT','READY','ACTIVE','REVIEW_PENDING','CANCELLING','ENDED')),
    outcome text check (outcome in ('ACCEPTED','FAILED','CANCELLED','SUPERSEDED')),
    entity_revision bigint not null default 0 check (entity_revision >= 0),
    contract_revision bigint not null default 0 check (contract_revision >= 0),
    current_attempt_id uuid,
    check ((lifecycle = 'ENDED') = (outcome is not null)),
    unique(task_id, workflow_id),
    unique(task_id, workflow_id, assigned_role),
    foreign key(workflow_id, project_id, goal_id) references wf_workflow(workflow_id, project_id, goal_id),
    foreign key(defect_id, project_id, goal_id) references wf_defect_lineage(defect_id, project_id, goal_id)
);

create table wf_attempt (
    attempt_id uuid primary key,
    task_id uuid not null,
    workflow_id uuid not null,
    binding_id uuid not null,
    binding_generation bigint not null check (binding_generation > 0),
    assigned_role text not null check (assigned_role in ('COORDINATOR','DEVELOPER','QA','INTEGRATOR')),
    lifecycle text not null check (lifecycle in ('CREATED','ADMITTED','ACTIVE','STOPPING','ENDED')),
    outcome text check (outcome in ('COMPLETED','FAILED','CANCELLED','INTERRUPTED','SUPERSEDED')),
    entity_revision bigint not null default 0 check (entity_revision >= 0),
    execution_closed boolean not null default false,
    current_turn_id uuid,
    check ((lifecycle = 'ENDED') = (outcome is not null)),
    check (not execution_closed or lifecycle = 'ENDED'),
    unique(attempt_id, task_id),
    foreign key(task_id, workflow_id) references wf_task(task_id, workflow_id),
    foreign key(binding_id, workflow_id) references wf_binding(binding_id, workflow_id),
    foreign key(task_id, workflow_id, assigned_role) references wf_task(task_id, workflow_id, assigned_role),
    foreign key(binding_id, workflow_id, assigned_role) references wf_binding(binding_id, workflow_id, role)
);
-- Terminal without confirmed execution closeout still occupies the task.
create unique index wf_attempt_one_open_per_task on wf_attempt(task_id)
    where lifecycle <> 'ENDED' or not execution_closed;
alter table wf_task add constraint wf_task_current_attempt_fk
    foreign key(current_attempt_id, task_id) references wf_attempt(attempt_id, task_id);

create table wf_turn (
    turn_id uuid primary key,
    attempt_id uuid not null references wf_attempt(attempt_id),
    run_id uuid not null,
    purpose text not null check (purpose in ('RECEIVE','EXECUTE','RECEIVE_AND_EXECUTE','CLARIFY','REVIEW','RECONCILE')),
    ordinal bigint not null check (ordinal > 0),
    entity_revision bigint not null default 0 check (entity_revision >= 0),
    unique(attempt_id, ordinal),
    unique(turn_id, attempt_id)
);
-- Persist the fixed runId before independent native admit; therefore intentionally no task_run FK.
create unique index wf_turn_fixed_run on wf_turn(run_id);
alter table wf_attempt add constraint wf_attempt_current_turn_fk
    foreign key(current_turn_id, attempt_id) references wf_turn(turn_id, attempt_id);

create function wf_terminal_immutable() returns trigger language plpgsql as $$
begin
    if new.entity_revision < old.entity_revision then
        raise exception 'entity revision cannot go backwards' using errcode = '23514';
    end if;
    if old.lifecycle = 'ENDED' and (new.lifecycle <> old.lifecycle or new.outcome is distinct from old.outcome) then
        raise exception 'terminal workflow entity cannot be reopened' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_workflow_terminal_immutable before update on wf_workflow
    for each row execute function wf_terminal_immutable();
create trigger wf_task_terminal_immutable before update on wf_task
    for each row execute function wf_terminal_immutable();
create trigger wf_attempt_terminal_immutable before update on wf_attempt
    for each row execute function wf_terminal_immutable();

create function wf_workflow_identity_immutable() returns trigger language plpgsql as $$
begin
    if new.workflow_id <> old.workflow_id or new.project_id <> old.project_id or new.host_id <> old.host_id
        or new.goal_id <> old.goal_id or new.grant_id <> old.grant_id or new.budget_scope_id <> old.budget_scope_id
        or new.predecessor_id is distinct from old.predecessor_id then
        raise exception 'workflow lineage identity is immutable' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_workflow_identity_no_reset before update on wf_workflow
    for each row execute function wf_workflow_identity_immutable();

create function wf_task_identity_immutable() returns trigger language plpgsql as $$
begin
    if new.task_id <> old.task_id or new.workflow_id <> old.workflow_id or new.project_id <> old.project_id or new.goal_id <> old.goal_id or new.assigned_role <> old.assigned_role
        or new.defect_id is distinct from old.defect_id then
        raise exception 'task identity and defect lineage are immutable' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_task_identity_no_reset before update on wf_task
    for each row execute function wf_task_identity_immutable();

create function wf_attempt_identity_immutable() returns trigger language plpgsql as $$
begin
    if new.attempt_id <> old.attempt_id or new.task_id <> old.task_id or new.workflow_id <> old.workflow_id
        or new.binding_id <> old.binding_id or new.binding_generation <> old.binding_generation or new.assigned_role <> old.assigned_role then
        raise exception 'attempt identity and binding generation are immutable' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_attempt_identity_no_reset before update on wf_attempt
    for each row execute function wf_attempt_identity_immutable();

create function wf_preserve_attempt_closeout() returns trigger language plpgsql as $$
begin
    if old.execution_closed and not new.execution_closed then
        raise exception 'confirmed closeout cannot be erased' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_attempt_closeout_monotonic before update on wf_attempt
    for each row execute function wf_preserve_attempt_closeout();

create function wf_preserve_turn_runid() returns trigger language plpgsql as $$
begin
    if new.turn_id <> old.turn_id or new.attempt_id <> old.attempt_id or new.ordinal <> old.ordinal or new.purpose <> old.purpose then
        raise exception 'turn identity and purpose are immutable' using errcode = '23514';
    end if;
    if old.run_id is distinct from new.run_id then
        raise exception 'fixed turn run id cannot change' using errcode = '23514';
    end if;
    return new;
end $$;
create trigger wf_turn_runid_immutable before update on wf_turn
    for each row execute function wf_preserve_turn_runid();

create function wf_profile_immutable() returns trigger language plpgsql as $$
begin
    raise exception 'profile snapshots are immutable' using errcode = '23514';
end $$;
create trigger wf_profile_no_update before update on wf_profile_snapshot
    for each row execute function wf_profile_immutable();
