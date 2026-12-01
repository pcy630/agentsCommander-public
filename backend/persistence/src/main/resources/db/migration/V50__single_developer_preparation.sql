-- Approved single-DEVELOPER preparation. V47/V48 and every old checksum remain unchanged.
create table wf_profile_stage (
 profile_id uuid primary key references wf_profile_snapshot(profile_id), workflow_id uuid not null references wf_workflow(workflow_id),
 configuration_sha256 text not null check(configuration_sha256 ~ '^[0-9a-f]{64}$'), staged_by uuid not null,
 credential_generation bigint not null, staged_at timestamptz not null default clock_timestamp()
);
create table wf_workspace_preparation (
 workspace_id uuid primary key, host_id uuid not null references wf_host_installation(host_id),
 project_id uuid not null references project(project_id),workflow_id uuid not null references wf_workflow(workflow_id),
 operation_id uuid not null unique,repository text not null,canonical_path text not null unique,actual_cwd text not null,
 base_revision text not null,path_identity_digest text not null,input_digest text not null,environment_digest text not null,
 physical_observation jsonb not null,observation_sha256 text not null,record_revision bigint not null default 0,
 state text not null check(state in ('STAGED','READY','BOUND','INVALID','RELEASED')),
 created_by uuid not null,credential_generation bigint not null,created_at timestamptz not null default clock_timestamp(),
 sealed_by uuid,sealed_generation bigint,sealed_at timestamptz,
 check(state not in ('READY','BOUND') or (sealed_by is not null and sealed_generation is not null and sealed_at is not null)),
 binding_id uuid,attempt_id uuid,execution_context_id uuid,
 check((binding_id is null and attempt_id is null and execution_context_id is null) or (binding_id is not null and attempt_id is not null and execution_context_id is not null)),
 check(state<>'BOUND' or binding_id is not null),check(state<>'READY' or binding_id is null),
 unique(workspace_id,workflow_id,project_id),unique(execution_context_id)
);
create table wf_profile_workspace_candidate (
 profile_id uuid primary key references wf_profile_snapshot(profile_id),workspace_id uuid not null unique references wf_workspace_preparation(workspace_id),
 workflow_id uuid not null references wf_workflow(workflow_id),created_at timestamptz not null default clock_timestamp()
);
create table wf_acceptance_requirement_set (
 requirement_set_id uuid primary key,project_id uuid not null references project(project_id),
 workflow_id uuid not null references wf_workflow(workflow_id),goal_id uuid not null references wf_goal_lineage(goal_id),
 command_id uuid not null,ordered_requirements jsonb not null,requirements_digest text not null,
 registered_by uuid not null,credential_generation bigint not null,registered_at timestamptz not null default clock_timestamp(),
 unique(goal_id),check(jsonb_typeof(ordered_requirements)='array' and jsonb_array_length(ordered_requirements) between 1 and 64)
);
create table wf_task_contract_snapshot (
 task_id uuid primary key references wf_task(task_id),workflow_id uuid not null references wf_workflow(workflow_id),
 requirement_set_id uuid not null references wf_acceptance_requirement_set(requirement_set_id),contract_revision bigint not null check(contract_revision=0),
 title text not null check(length(btrim(title))>0),contract_json jsonb not null,contract_digest text not null,
 created_at timestamptz not null default clock_timestamp()
);
create table wf_execution_context (
 execution_context_id uuid primary key,host_id uuid not null references wf_host_installation(host_id),project_id uuid not null references project(project_id),
 workflow_id uuid not null references wf_workflow(workflow_id),task_id uuid not null references wf_task(task_id),
 attempt_id uuid not null unique references wf_attempt(attempt_id),binding_id uuid not null unique references wf_binding(binding_id),
 binding_generation bigint not null check(binding_generation>0),profile_id uuid not null references wf_profile_snapshot(profile_id),
 workspace_id uuid not null unique references wf_workspace_preparation(workspace_id),conversation_id uuid not null unique,
 profile_key bytea not null,key_sha256 text not null,probe_id uuid not null references wf_profile_qualification_probe(probe_id),
 observation_sha256 text not null,assessment_id uuid not null references wf_profile_qualification_assessment(assessment_id),review_sha256 text not null,
 qualification_generation bigint not null default 1,created_at timestamptz not null default clock_timestamp(),
 unique(execution_context_id,workflow_id,project_id)
);
alter table wf_workspace_preparation add foreign key(binding_id) references wf_binding(binding_id) deferrable initially deferred;
alter table wf_workspace_preparation add foreign key(attempt_id) references wf_attempt(attempt_id) deferrable initially deferred;
alter table wf_workspace_preparation add foreign key(execution_context_id) references wf_execution_context(execution_context_id) deferrable initially deferred;
create function wf_preparation_immutable() returns trigger language plpgsql as $$ begin
 raise exception 'workflow preparation snapshot is immutable' using errcode='23514';
end $$;
create trigger wf_profile_stage_immutable before update on wf_profile_stage for each row execute function wf_preparation_immutable();
create trigger wf_profile_candidate_immutable before update on wf_profile_workspace_candidate for each row execute function wf_preparation_immutable();
create trigger wf_requirement_set_immutable before update on wf_acceptance_requirement_set for each row execute function wf_preparation_immutable();
create trigger wf_task_contract_immutable before update on wf_task_contract_snapshot for each row execute function wf_preparation_immutable();
create trigger wf_execution_context_immutable before update on wf_execution_context for each row execute function wf_preparation_immutable();
create function wf_workspace_preparation_monotonic() returns trigger language plpgsql as $$ begin
 if (to_jsonb(new)-array['state','record_revision','binding_id','attempt_id','execution_context_id','input_digest','environment_digest','physical_observation','observation_sha256','sealed_by','sealed_generation','sealed_at'])
 is distinct from (to_jsonb(old)-array['state','record_revision','binding_id','attempt_id','execution_context_id','input_digest','environment_digest','physical_observation','observation_sha256','sealed_by','sealed_generation','sealed_at'])
 or new.record_revision<>old.record_revision+1
 or (old.state='STAGED' and new.state not in ('READY','INVALID','RELEASED'))
 or (old.state<>'STAGED' and row(new.input_digest,new.environment_digest,new.physical_observation,new.observation_sha256,new.sealed_by,new.sealed_generation,new.sealed_at) is distinct from row(old.input_digest,old.environment_digest,old.physical_observation,old.observation_sha256,old.sealed_by,old.sealed_generation,old.sealed_at))
 or (old.state='READY' and new.state not in ('BOUND','INVALID','RELEASED'))
 or (old.state='BOUND' and new.state not in ('INVALID','RELEASED'))
 or old.state in ('INVALID','RELEASED')
 or (old.binding_id is not null and row(new.binding_id,new.attempt_id,new.execution_context_id) is distinct from row(old.binding_id,old.attempt_id,old.execution_context_id)) then
 raise exception 'workspace preparation cannot be reset or rebound' using errcode='23514';end if;return new;
end $$;
create trigger wf_workspace_preparation_monotonic before update on wf_workspace_preparation for each row execute function wf_workspace_preparation_monotonic();
create function wf_preparation_aggregate_final() returns trigger language plpgsql as $$
declare x wf_execution_context;
begin
 select * into x from wf_execution_context where execution_context_id=new.execution_context_id;
 if not found then return null;end if;
 if not exists(select 1 from wf_workspace_preparation p join wf_binding b on b.binding_id=x.binding_id
 join wf_attempt a on a.attempt_id=x.attempt_id join wf_task t on t.task_id=x.task_id
 join wf_task_contract_snapshot c on c.task_id=t.task_id and c.workflow_id=x.workflow_id
 join wf_acceptance_requirement_set rs on rs.requirement_set_id=c.requirement_set_id
 join wf_workflow w on w.workflow_id=x.workflow_id and w.project_id=x.project_id and w.host_id=x.host_id
 join wf_goal_lineage g on g.goal_id=w.goal_id and g.project_id=x.project_id
 join wf_profile_snapshot ps on ps.profile_id=x.profile_id and ps.workflow_id=x.workflow_id
 join wf_profile_qualification_probe qp on qp.probe_id=x.probe_id and qp.profile_id=x.profile_id
 join wf_profile_qualification_assessment qa on qa.assessment_id=x.assessment_id and qa.probe_id=qp.probe_id
 where rs.goal_id=w.goal_id and rs.project_id=x.project_id
 and g.acceptance_reference='workflow-requirements:'||rs.requirement_set_id::text||':'||rs.requirements_digest
 and qp.key_sha256=x.key_sha256 and qp.profile_key=x.profile_key and qp.observations_sha256=x.observation_sha256
 and qa.observation_sha256=x.observation_sha256 and qa.review_sha256=x.review_sha256
 and p.workspace_id=x.workspace_id and p.workflow_id=x.workflow_id and p.project_id=x.project_id
 and p.state in ('BOUND','INVALID','RELEASED') and p.attempt_id=x.attempt_id and p.binding_id=x.binding_id and p.execution_context_id=x.execution_context_id
 and b.workflow_id=x.workflow_id and b.generation=x.binding_generation and b.profile_id=x.profile_id and b.role='DEVELOPER'
 and a.workflow_id=x.workflow_id and a.task_id=t.task_id and a.binding_id=b.binding_id and a.binding_generation=b.generation
 and t.current_attempt_id=a.attempt_id and t.workflow_id=x.workflow_id and t.contract_revision=c.contract_revision) then
 raise exception 'prepared execution context requires the complete same-scope aggregate' using errcode='23514';end if;return null;
end $$;
create constraint trigger wf_preparation_aggregate_final after insert on wf_execution_context deferrable initially deferred for each row execute function wf_preparation_aggregate_final();

alter table wf_task alter constraint wf_task_current_attempt_fk deferrable initially deferred;
alter table wf_attempt alter constraint wf_attempt_current_turn_fk deferrable initially deferred;
create function wf_preparation_cleanup_marked(p_workflow uuid) returns boolean language sql stable as $$
 select exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted and objsubid=1
 and classid=((hashtextextended('wf-preparation-cleanup:'||p_workflow::text,49)>>32)&4294967295)::oid
 and objid=(hashtextextended('wf-preparation-cleanup:'||p_workflow::text,49)&4294967295)::oid)
$$;
create or replace function wf_immutable_message_fact() returns trigger language plpgsql as $$
begin
 if tg_op='DELETE' and tg_table_name in ('wf_event','wf_command_inbox') then
  if wf_preparation_cleanup_marked(old.workflow_id) then return old;end if;
 end if;
 raise exception 'immutable command, event, or message fact' using errcode='23514';
end $$;
create function wf_delete_prepared_workflows(p_project uuid) returns void language plpgsql as $$
declare wid uuid;
begin
 if not exists(select 1 from wf_workflow where project_id=p_project) then return;end if;
 if not exists(select 1 from pg_locks where pid=pg_backend_pid() and granted and relation='task_run'::regclass and mode in ('ShareRowExclusiveLock','ExclusiveLock','AccessExclusiveLock')) then raise exception 'workflow cleanup requires actual A06 claim lock' using errcode='23514';end if;
 if exists(select 1 from wf_workflow w where w.project_id=p_project and not exists(select 1 from wf_profile_stage p where p.workflow_id=w.workflow_id))
 or exists(select 1 from wf_claim_reservation where project_id=p_project)
 or exists(select 1 from wf_claim_resource where holder_project_id=p_project)
 or exists(select 1 from wf_turn t join wf_attempt a on a.attempt_id=t.attempt_id join wf_workflow w on w.workflow_id=a.workflow_id where w.project_id=p_project)
 or exists(select 1 from wf_control_event where project_id=p_project)
 or exists(select 1 from task_run where project_id=p_project and (state<>'ENDED' or (started_at is not null and stopped_at is null)))
 or exists(select 1 from wf_profile_qualification_probe p where p.project_id=p_project and (p.phase<>'COMPLETE' or (p.stop_status='UNKNOWN' and not exists(select 1 from wf_profile_qualification_stop s where s.probe_id=p.probe_id)))) then
 raise exception 'workflow execution/control/stop facts require full BE108 cleanup' using errcode='23514';end if;
 for wid in select workflow_id from wf_workflow where project_id=p_project order by workflow_id loop
  perform pg_advisory_xact_lock(hashtextextended('wf-preparation-cleanup:'||wid::text,49));
 end loop;
 delete from wf_execution_context where project_id=p_project;
 delete from wf_profile_qualification_probe where project_id=p_project;
 delete from wf_profile_workspace_candidate where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_workspace_preparation where project_id=p_project;
 delete from wf_task_contract_snapshot where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_attempt where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_task where project_id=p_project;
 delete from wf_binding where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_profile_stage where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_profile_snapshot where workflow_id in (select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_acceptance_requirement_set where project_id=p_project;
 delete from wf_consumer_inbox where effect_id in (select effect_id from wf_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project));
 delete from wf_outbox where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_projection_gap where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_event where workflow_id in(select workflow_id from wf_workflow where project_id=p_project);
 delete from wf_command_inbox where project_id=p_project;
 delete from wf_workflow where project_id=p_project;
 delete from wf_defect_lineage where project_id=p_project;
 delete from wf_budget_scope where project_id=p_project;
 delete from wf_authorization_grant where project_id=p_project;
 delete from wf_goal_lineage where project_id=p_project;
end $$;
do $outer$ declare s text:=current_schema();begin
 execute format('alter function wf_delete_prepared_workflows(uuid) security definer');
 execute format('alter function wf_delete_prepared_workflows(uuid) set search_path to pg_catalog,%I,pg_temp',s);
 execute format('revoke all on function wf_delete_prepared_workflows(uuid) from public');
 execute format('alter function wf_preparation_cleanup_marked(uuid) security definer');
 execute format('alter function wf_preparation_cleanup_marked(uuid) set search_path to pg_catalog,%I,pg_temp',s);
end $outer$;

-- Every actual new task/attempt consumer shares the root budget, including older repository callers.
create function wf_prepare_task_capacity() returns trigger language plpgsql as $$
declare bid uuid; maximum integer; total bigint;
begin
 select budget_scope_id into strict bid from wf_workflow where workflow_id=new.workflow_id;
 select max_tasks into strict maximum from wf_budget_scope where budget_scope_id=bid for update;
 select count(*) into total from wf_task t join wf_workflow w on w.workflow_id=t.workflow_id where w.budget_scope_id=bid;
 if total>=maximum then raise exception 'workflow task budget exhausted' using errcode='23514';end if;return new;
end $$;
create trigger wf_prepare_task_capacity before insert on wf_task for each row execute function wf_prepare_task_capacity();
create function wf_prepare_attempt_charge() returns trigger language plpgsql as $$
declare bid uuid; prior bigint; charged integer;
begin
 select budget_scope_id into strict bid from wf_workflow where workflow_id=new.workflow_id and lifecycle='ACTIVE';
 perform 1 from wf_budget_scope where budget_scope_id=bid for update;
 select count(*) into prior from wf_attempt a join wf_workflow w on w.workflow_id=a.workflow_id where w.budget_scope_id=bid;
 update wf_budget_scope set used_attempts=used_attempts+1,revision=revision+1 where budget_scope_id=bid
 and used_attempts>=prior and used_attempts<max_attempts and used_calls+reserved_calls<max_calls and max_wall_seconds>0;
 get diagnostics charged=row_count;
 if charged<>1 then raise exception 'workflow attempt budget exhausted or old usage unreconciled' using errcode='23514';end if;return new;
end $$;
create trigger wf_prepare_attempt_charge before insert on wf_attempt for each row execute function wf_prepare_attempt_charge();
